package com.hk.ordersservice.service;

import com.hk.ordersservice.dto.OrderCreateRequest;
import com.hk.ordersservice.dto.OrderItemRequest;
import com.hk.ordersservice.entity.Product;
import com.hk.ordersservice.entity.User;
import com.hk.ordersservice.exception.InsufficientStockException;
import com.hk.ordersservice.repository.OrderItemRepository;
import com.hk.ordersservice.repository.OrderRepository;
import com.hk.ordersservice.repository.OutboxEventRepository;
import com.hk.ordersservice.repository.ProductRepository;
import com.hk.ordersservice.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
class ConcurrentStockReservationIntegrationTest {

    @Autowired
    private OrderService orderService;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private OrderItemRepository orderItemRepository;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    private User testUser;

    @BeforeEach
    void setUp() {
        outboxEventRepository.deleteAll();
        orderItemRepository.deleteAll();
        orderRepository.deleteAll();
        productRepository.deleteAll();
        userRepository.deleteAll();

        testUser = userRepository.save(User.builder()
                .name("Concurrent Buyer")
                .email("concurrent-buyer@example.com")
                .address("123 Flash Sale St")
                .build());
    }

    @Test
    void concurrentFlashSaleOrdersOnHotProductAllSucceedWithoutOptimisticConflicts() throws Exception {
        int threads = 20;
        Product hotProduct = productRepository.save(Product.builder()
                .name("Hot SKU")
                .unitPrice(new BigDecimal("25.00"))
                .quantity(threads)
                .build());

        List<OrderCreateRequest> requests = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            requests.add(OrderCreateRequest.builder()
                    .userId(testUser.getId())
                    .idempotencyKey(UUID.randomUUID().toString())
                    .items(List.of(OrderItemRequest.builder()
                            .productId(hotProduct.getId())
                            .quantity(1)
                            .build()))
                    .build());
        }

        ConcurrencyOutcome outcome = runConcurrently(requests);

        assertEquals(threads, outcome.successCount, "All valid concurrent buyers should succeed without 409 conflicts");
        assertEquals(0, outcome.insufficientStockCount);
        assertTrue(outcome.unexpectedErrors.isEmpty(), "Unexpected errors: " + outcome.unexpectedErrors);
        assertEquals(0, productRepository.findById(hotProduct.getId()).orElseThrow().getQuantity());
        assertEquals(threads, orderRepository.count());
    }

    @Test
    void concurrentBuyersExceedingStockNeverOversell() throws Exception {
        int availableStock = 10;
        int buyers = 18;
        Product limitedProduct = productRepository.save(Product.builder()
                .name("Limited Drops")
                .unitPrice(new BigDecimal("49.00"))
                .quantity(availableStock)
                .build());

        List<OrderCreateRequest> requests = new ArrayList<>();
        for (int i = 0; i < buyers; i++) {
            requests.add(OrderCreateRequest.builder()
                    .userId(testUser.getId())
                    .idempotencyKey(UUID.randomUUID().toString())
                    .items(List.of(OrderItemRequest.builder()
                            .productId(limitedProduct.getId())
                            .quantity(1)
                            .build()))
                    .build());
        }

        ConcurrencyOutcome outcome = runConcurrently(requests);

        assertEquals(availableStock, outcome.successCount);
        assertEquals(buyers - availableStock, outcome.insufficientStockCount);
        assertTrue(outcome.unexpectedErrors.isEmpty(), "Unexpected errors: " + outcome.unexpectedErrors);
        assertEquals(0, productRepository.findById(limitedProduct.getId()).orElseThrow().getQuantity());
        assertEquals(availableStock, orderRepository.count());
        assertEquals(availableStock, outboxEventRepository.count());
    }

    @Test
    void oppositeOrderMultiItemCartsCompleteWithoutDeadlock() throws Exception {
        Product productA = productRepository.save(Product.builder()
                .name("Phone")
                .unitPrice(new BigDecimal("500.00"))
                .quantity(20)
                .build());
        Product productB = productRepository.save(Product.builder()
                .name("Case")
                .unitPrice(new BigDecimal("20.00"))
                .quantity(20)
                .build());

        List<OrderCreateRequest> requests = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            List<OrderItemRequest> items = (i % 2 == 0)
                    ? List.of(
                            OrderItemRequest.builder().productId(productA.getId()).quantity(1).build(),
                            OrderItemRequest.builder().productId(productB.getId()).quantity(1).build())
                    : List.of(
                            OrderItemRequest.builder().productId(productB.getId()).quantity(1).build(),
                            OrderItemRequest.builder().productId(productA.getId()).quantity(1).build());

            requests.add(OrderCreateRequest.builder()
                    .userId(testUser.getId())
                    .idempotencyKey(UUID.randomUUID().toString())
                    .items(items)
                    .build());
        }

        ConcurrencyOutcome outcome = runConcurrently(requests);

        assertEquals(16, outcome.successCount);
        assertTrue(outcome.unexpectedErrors.isEmpty(), "Unexpected errors: " + outcome.unexpectedErrors);
        assertEquals(4, productRepository.findById(productA.getId()).orElseThrow().getQuantity());
        assertEquals(4, productRepository.findById(productB.getId()).orElseThrow().getQuantity());
    }

    private ConcurrencyOutcome runConcurrently(List<OrderCreateRequest> requests) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(requests.size());
        CountDownLatch ready = new CountDownLatch(requests.size());
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger successCount = new AtomicInteger();
        AtomicInteger insufficientStockCount = new AtomicInteger();
        List<Throwable> unexpectedErrors = java.util.Collections.synchronizedList(new ArrayList<>());

        List<Callable<Void>> tasks = requests.stream().map(req -> (Callable<Void>) () -> {
            ready.countDown();
            go.await();
            try {
                orderService.createOrder(req);
                successCount.incrementAndGet();
            } catch (InsufficientStockException e) {
                insufficientStockCount.incrementAndGet();
            } catch (Throwable t) {
                unexpectedErrors.add(t);
            }
            return null;
        }).toList();

        List<Future<Void>> futures = new ArrayList<>();
        for (Callable<Void> task : tasks) {
            futures.add(pool.submit(task));
        }
        assertTrue(ready.await(10, TimeUnit.SECONDS));
        go.countDown();

        for (Future<Void> f : futures) {
            f.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();

        return new ConcurrencyOutcome(successCount.get(), insufficientStockCount.get(), unexpectedErrors);
    }

    private record ConcurrencyOutcome(int successCount, int insufficientStockCount, List<Throwable> unexpectedErrors) {
    }
}

