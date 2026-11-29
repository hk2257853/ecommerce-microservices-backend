package com.hk.ordersservice.service;

import com.hk.common.dto.OrderCreatedEvent;
import com.hk.ordersservice.dto.OrderCreateRequest;
import com.hk.ordersservice.dto.OrderItemRequest;
import com.hk.ordersservice.dto.OrderResponse;
import com.hk.ordersservice.entity.Order;
import com.hk.ordersservice.entity.Product;
import com.hk.ordersservice.entity.User;
import com.hk.ordersservice.exception.InsufficientStockException;
import com.hk.ordersservice.exception.ResourceNotFoundException;
import com.hk.ordersservice.factory.OrderFactory;
import com.hk.ordersservice.mapper.OrderMapper;
import com.hk.ordersservice.publisher.OrderEventPublisherIF;
import com.hk.ordersservice.repository.OrderRepository;
import com.hk.ordersservice.repository.ProductRepository;
import com.hk.ordersservice.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Isolates PostgreSQL order persistence inside its own transaction boundary so
 * Redis latency never holds DB connections and unique-key failures roll back
 * cleanly before fallback reads run.
 */
@Service
@RequiredArgsConstructor
public class OrderPersistenceService {

    private final OrderRepository orderRepository;
    private final UserRepository userRepository;
    private final ProductRepository productRepository;
    private final OrderFactory orderFactory;
    private final OrderMapper orderMapper;
    private final OrderEventPublisherIF orderEventPublisher;

    /**
     * Persists a new order, outbox event, and atomic stock reservation, or returns
     * an already committed order if the idempotency key exists in PostgreSQL.
     */
    @Transactional(timeout = 3)
    public OrderResponse createOrderTransactionally(OrderCreateRequest request) {
        Optional<OrderResponse> existing = orderRepository.findByIdempotencyKey(request.getIdempotencyKey())
                .map(orderMapper::toOrderResponse);
        if (existing.isPresent()) {
            return existing.get();
        }

        User user = userRepository.findById(request.getUserId())
                .orElseThrow(() -> new ResourceNotFoundException("User", "id", request.getUserId()));

        Map<Long, Integer> sortedQuantitiesByProductId = aggregateSortedQuantities(request.getItems());
        List<Long> sortedProductIds = List.copyOf(sortedQuantitiesByProductId.keySet());

        List<Product> products = productRepository.findAllById(sortedProductIds);
        if (products.size() != sortedProductIds.size()) {
            throw new ResourceNotFoundException("One or more products not found");
        }

        validateInitialStock(sortedQuantitiesByProductId, products);

        Order order = orderFactory.createOrder(user, request.getItems(), products, request.getIdempotencyKey());
        Order savedOrder = orderRepository.save(order);
        OrderResponse orderResponse = orderMapper.toOrderResponse(savedOrder);

        // Enqueue order created event in the same DB transaction before acquiring hot-SKU locks
        OrderCreatedEvent event = OrderCreatedEvent.builder()
                .orderId(savedOrder.getId())
                .userId(savedOrder.getUser().getId())
                .totalAmount(savedOrder.getTotalAmount())
                .createdAt(savedOrder.getCreatedAt())
                .build();
        orderEventPublisher.publishOrderCreated(event);

        // Reserve stock last inside the DB transaction so shared product row locks are held for the shortest window
        decrementStockAtomically(sortedQuantitiesByProductId, products);

        return orderResponse;
    }

    /**
     * Reads an existing order by idempotency key in a fresh read-only transaction
     * after a concurrent unique-constraint rollback.
     */
    @Transactional(readOnly = true)
    public Optional<OrderResponse> findExistingOrderResponse(String idempotencyKey) {
        return orderRepository.findByIdempotencyKey(idempotencyKey)
                .map(orderMapper::toOrderResponse);
    }

    private void validateInitialStock(Map<Long, Integer> sortedQuantitiesByProductId, List<Product> products) {
        // Fast pre-check on aggregated quantities; atomic UPDATE below enforces concurrency safety
        sortedQuantitiesByProductId.forEach((productId, requestedQuantity) -> {
            Product product = findProductById(products, productId);
            if (product.getQuantity() < requestedQuantity) {
                throw new InsufficientStockException(
                        product.getId(),
                        product.getName(),
                        requestedQuantity,
                        product.getQuantity());
            }
        });
    }

    private Map<Long, Integer> aggregateSortedQuantities(List<OrderItemRequest> items) {
        Map<Long, Integer> quantitiesByProductId = new TreeMap<>();
        items.forEach(item -> quantitiesByProductId.merge(item.getProductId(), item.getQuantity(), Integer::sum));
        return quantitiesByProductId;
    }

    private void decrementStockAtomically(Map<Long, Integer> sortedQuantitiesByProductId, List<Product> products) {
        LocalDateTime now = LocalDateTime.now();
        sortedQuantitiesByProductId.forEach((productId, requestedQuantity) -> {
            int updatedRows = productRepository.decrementStockIfAvailable(productId, requestedQuantity, now);
            if (updatedRows == 0) {
                Product product = findProductById(products, productId);
                int availableNow = productRepository.findQuantityById(productId).orElse(0);
                throw new InsufficientStockException(
                        product.getId(),
                        product.getName(),
                        requestedQuantity,
                        availableNow);
            }
        });
    }

    private Product findProductById(List<Product> products, Long productId) {
        return products.stream()
                .filter(product -> product.getId().equals(productId))
                .findFirst()
                .orElseThrow(() -> new RuntimeException("Product not found with ID: " + productId));
    }
}

