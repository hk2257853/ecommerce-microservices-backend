package com.hk.ordersservice.service;

import com.hk.ordersservice.dto.OrderCreateRequest;
import com.hk.ordersservice.dto.OrderItemResponse;
import com.hk.ordersservice.dto.OrderResponse;
import com.hk.ordersservice.entity.Order;
import com.hk.ordersservice.entity.OrderItem;
import com.hk.ordersservice.exception.IdempotencyKeyExistsException;
import com.hk.ordersservice.mapper.OrderMapper;
import com.hk.ordersservice.repository.OrderItemRepository;
import com.hk.ordersservice.repository.OrderRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class OrderService {

        private final OrderRepository orderRepository;
        private final OrderItemRepository orderItemRepository;
        private final OrderMapper orderMapper;
        private final IdempotencyService idempotencyService;
        private final OrderPersistenceService orderPersistenceService;

        public OrderResponse createOrder(OrderCreateRequest request) {
                long startTime = System.currentTimeMillis();
                String idempotencyKey = request.getIdempotencyKey();
                log.info("Starting order creation for userId: {}, idempotencyKey: {}", request.getUserId(),
                                idempotencyKey);

                // Check idempotency first - if result already exists, return it
                OrderResponse existingOrderResponse = idempotencyService.get("orders", "create",
                                idempotencyKey, OrderResponse.class);
                if (existingOrderResponse != null) {
                        long elapsed = System.currentTimeMillis() - startTime;
                        log.info("Returning cached response for duplicate request, elapsed: {}ms", elapsed);
                        return existingOrderResponse;
                }

                boolean lockAcquired = idempotencyService.tryStart("orders", "create", idempotencyKey);

                // Incase i don't get a lock Ideally would just throw
                // IdempotencyKeyExistsException, but there's an edge case where the other
                // thread has already processed the request (as we have a 5min TTL on the
                // PROCESSING state n try start returns null for it). That thread's response
                // goes back to its own caller, not ours (latest caller).
                if (!lockAcquired) {
                        OrderResponse concurrentResponse = idempotencyService.get("orders", "create",
                                        idempotencyKey, OrderResponse.class);
                        if (concurrentResponse != null) {
                                long elapsed = System.currentTimeMillis() - startTime;
                                log.info("Returning concurrent response after lock failure, elapsed: {}ms", elapsed);
                                return concurrentResponse;
                        }
                        Optional<OrderResponse> persistedOrder = findAndCacheExistingOrder(idempotencyKey);
                        if (persistedOrder.isPresent()) {
                                long elapsed = System.currentTimeMillis() - startTime;
                                log.info("Returning persisted response after Redis lock conflict, elapsed: {}ms",
                                                elapsed);
                                return persistedOrder.get();
                        }
                        long elapsed = System.currentTimeMillis() - startTime;
                        log.info("Lock not acquired for concurrent request, throwing exception, elapsed: {}ms",
                                        elapsed);
                        throw new IdempotencyKeyExistsException(idempotencyKey, null);
                }

                try {
                        OrderResponse orderResponse = orderPersistenceService.createOrderTransactionally(request);

                        // Store idempotency mapping after DB commit so cache only reflects persisted orders
                        idempotencyService.save("orders", "create", idempotencyKey, orderResponse);

                        long elapsed = System.currentTimeMillis() - startTime;
                        log.info("Order created successfully with orderId: {}, elapsed: {}ms",
                                        orderResponse.getOrderId(), elapsed);

                        return orderResponse;
                } catch (DataIntegrityViolationException e) {
                        // A concurrent caller committed the same idempotencyKey after Redis failed open
                        Optional<OrderResponse> existingOrder = findAndCacheExistingOrder(idempotencyKey);
                        if (existingOrder.isPresent()) {
                                long elapsed = System.currentTimeMillis() - startTime;
                                log.info("Resolved duplicate idempotency key from DB fallback, orderId: {}, elapsed: {}ms",
                                                existingOrder.get().getOrderId(), elapsed);
                                return existingOrder.get();
                        }
                        idempotencyService.clear("orders", "create", idempotencyKey);
                        if (isIdempotencyConstraintViolation(e)) {
                                throw new IdempotencyKeyExistsException(idempotencyKey, null);
                        }
                        throw e;
                } catch (RuntimeException e) {
                        // Clean up the PROCESSING lock on failure
                        idempotencyService.clear("orders", "create", idempotencyKey);
                        throw e;
                }
        }

        @Transactional(readOnly = true)
        public List<OrderResponse> getOrdersByUserId(Long userId) {
                List<Order> orders = orderRepository.findByUserId(userId);
                return orders.stream()
                                .map(orderMapper::toOrderResponse)
                                .collect(Collectors.toList());
        }

        @Transactional(readOnly = true)
        public List<OrderItemResponse> getOrderItemsByOrderId(Long orderId) {
                List<OrderItem> orderItems = orderItemRepository.findByOrderId(orderId);
                return orderItems.stream()
                                .map(item -> OrderItemResponse.builder()
                                                .productId(item.getProduct().getId())
                                                .quantity(item.getQuantity())
                                                .unitPrice(item.getUnitPrice())
                                                .build())
                                .collect(Collectors.toList());
        }

        private Optional<OrderResponse> findAndCacheExistingOrder(String idempotencyKey) {
                Optional<OrderResponse> existing = orderPersistenceService.findExistingOrderResponse(idempotencyKey);
                existing.ifPresent(response -> idempotencyService.save("orders", "create", idempotencyKey, response));
                return existing;
        }

        private boolean isIdempotencyConstraintViolation(Throwable error) {
                Throwable current = error;
                while (current != null) {
                        if (current instanceof ConstraintViolationException cve && cve.getConstraintName() != null
                                        && cve.getConstraintName().toLowerCase(Locale.ROOT)
                                                        .contains("uk_orders_idempotency_key")) {
                                return true;
                        }
                        String message = current.getMessage();
                        if (message != null) {
                                String lower = message.toLowerCase(Locale.ROOT);
                                if (lower.contains("uk_orders_idempotency_key") || lower.contains("idempotency_key")) {
                                        return true;
                                }
                        }
                        current = current.getCause();
                }
                return false;
        }
}
