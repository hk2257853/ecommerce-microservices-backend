package com.hk.ordersservice.service;

import com.hk.ordersservice.dto.OrderCreateRequest;
import com.hk.ordersservice.dto.OrderItemRequest;
import com.hk.ordersservice.dto.OrderResponse;
import com.hk.ordersservice.entity.Product;
import com.hk.ordersservice.entity.User;
import com.hk.ordersservice.repository.OrderItemRepository;
import com.hk.ordersservice.repository.OrderRepository;
import com.hk.ordersservice.repository.OutboxEventRepository;
import com.hk.ordersservice.repository.ProductRepository;
import com.hk.ordersservice.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class IdempotencyFallbackIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private OrderItemRepository orderItemRepository;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @MockitoBean
    private IdempotencyService idempotencyService;

    private User testUser;

    @BeforeEach
    void setUp() {
        outboxEventRepository.deleteAll();
        orderItemRepository.deleteAll();
        orderRepository.deleteAll();
        productRepository.deleteAll();
        userRepository.deleteAll();

        testUser = userRepository.save(User.builder()
                .name("Retry Buyer")
                .email("retry-buyer@example.com")
                .address("101 Fallback Ave")
                .build());

        // Simulate Redis outage where circuit breaker fails open on idempotency checks
        when(idempotencyService.get(anyString(), anyString(), anyString(), any())).thenReturn(null);
        when(idempotencyService.tryStart(anyString(), anyString(), anyString())).thenReturn(true);
    }

    @Test
    void sequentialRetryWithRedisDownAndDepletedStockReturnsSameOrderWithoutDuplicate() {
        Product lastItem = productRepository.save(Product.builder()
                .name("Last Unit SKU")
                .unitPrice(new BigDecimal("99.00"))
                .quantity(1)
                .build());

        String idempotencyKey = "seq-fallback-" + UUID.randomUUID();
        OrderCreateRequest request = OrderCreateRequest.builder()
                .userId(testUser.getId())
                .idempotencyKey(idempotencyKey)
                .items(List.of(OrderItemRequest.builder()
                        .productId(lastItem.getId())
                        .quantity(1)
                        .build()))
                .build();

        String url = "http://localhost:" + port + "/api/orders";
        ResponseEntity<OrderResponse> first = restTemplate.postForEntity(url, request, OrderResponse.class);
        ResponseEntity<OrderResponse> retry = restTemplate.postForEntity(url, request, OrderResponse.class);

        assertEquals(HttpStatus.CREATED, first.getStatusCode());
        assertEquals(HttpStatus.CREATED, retry.getStatusCode());
        assertNotNull(first.getBody());
        assertNotNull(retry.getBody());
        assertEquals(first.getBody().getOrderId(), retry.getBody().getOrderId());
        assertEquals(1, orderRepository.count());
        assertEquals(1, outboxEventRepository.count());
        assertEquals(0, productRepository.findById(lastItem.getId()).orElseThrow().getQuantity());
    }

    @Test
    void concurrentDoubleClickBurstWithRedisDownCreatesSingleOrder() throws Exception {
        int threads = 8;
        Product product = productRepository.save(Product.builder()
                .name("Flash Checkout SKU")
                .unitPrice(new BigDecimal("45.00"))
                .quantity(10)
                .build());

        String idempotencyKey = "burst-fallback-" + UUID.randomUUID();
        OrderCreateRequest request = OrderCreateRequest.builder()
                .userId(testUser.getId())
                .idempotencyKey(idempotencyKey)
                .items(List.of(OrderItemRequest.builder()
                        .productId(product.getId())
                        .quantity(1)
                        .build()))
                .build();

        String url = "http://localhost:" + port + "/api/orders";
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ResponseEntity<OrderResponse>>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < threads; i++) {
                Callable<ResponseEntity<OrderResponse>> task = () -> {
                    ready.countDown();
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    return restTemplate.postForEntity(url, request, OrderResponse.class);
                };
                futures.add(pool.submit(task));
            }

            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();

            Set<Long> returnedOrderIds = new HashSet<>();
            for (Future<ResponseEntity<OrderResponse>> future : futures) {
                ResponseEntity<OrderResponse> response = future.get(15, TimeUnit.SECONDS);
                assertTrue(response.getStatusCode() == HttpStatus.CREATED
                                || response.getStatusCode() == HttpStatus.CONFLICT,
                        "Unexpected status code: " + response.getStatusCode());
                if (response.getStatusCode() == HttpStatus.CREATED) {
                    assertNotNull(response.getBody());
                    returnedOrderIds.add(response.getBody().getOrderId());
                }
            }

            assertEquals(1, returnedOrderIds.size(), "Expected single unique orderId across burst: " + returnedOrderIds);
            assertEquals(1, orderRepository.count());
            assertEquals(1, outboxEventRepository.count());
            assertEquals(9, productRepository.findById(product.getId()).orElseThrow().getQuantity());
        } finally {
            pool.shutdownNow();
        }
    }
}

