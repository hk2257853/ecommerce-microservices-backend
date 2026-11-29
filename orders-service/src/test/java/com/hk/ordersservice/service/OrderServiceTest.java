package com.hk.ordersservice.service;

import com.hk.ordersservice.dto.OrderCreateRequest;
import com.hk.ordersservice.dto.OrderItemRequest;
import com.hk.ordersservice.dto.OrderItemResponse;
import com.hk.ordersservice.dto.OrderResponse;
import com.hk.ordersservice.entity.*;
import com.hk.ordersservice.exception.IdempotencyKeyExistsException;
import com.hk.ordersservice.exception.InsufficientStockException;
import com.hk.ordersservice.exception.ResourceNotFoundException;
import com.hk.ordersservice.factory.OrderFactory;
import com.hk.ordersservice.mapper.OrderMapper;
import com.hk.ordersservice.publisher.OrderEventPublisherIF;
import com.hk.ordersservice.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

        @Mock
        private OrderRepository orderRepository;

        @Mock
        private UserRepository userRepository;

        @Mock
        private ProductRepository productRepository;

        @Mock
        private OrderItemRepository orderItemRepository;

        @Mock
        private OrderFactory orderFactory;

        @Mock
        private OrderMapper orderMapper;

        @Mock
        private IdempotencyService idempotencyService;

        @Mock
        private OrderEventPublisherIF orderEventPublisher;

        private OrderPersistenceService orderPersistenceService;

        private OrderService orderService;

        private User testUser;
        private Product testProduct1;
        private Product testProduct2;
        private OrderCreateRequest orderRequest;
        private Order testOrder;
        private OrderResponse orderResponse;
        private String testIdempotencyKey;

        @BeforeEach
        void setUp() {
                orderPersistenceService = new OrderPersistenceService(
                                orderRepository,
                                userRepository,
                                productRepository,
                                orderFactory,
                                orderMapper,
                                orderEventPublisher);
                orderService = new OrderService(
                                orderRepository,
                                orderItemRepository,
                                orderMapper,
                                idempotencyService,
                                orderPersistenceService);

                // Generate unique idempotency key for each test
                testIdempotencyKey = UUID.randomUUID().toString();

                // Create test user
                testUser = User.builder()
                                .id(1L)
                                .name("Test User")
                                .email("test-orderservice@example.com")
                                .address("123 Test St")
                                .createdAt(LocalDateTime.now())
                                .updatedAt(LocalDateTime.now())
                                .build();

                // Create test products
                testProduct1 = Product.builder()
                                .id(1L)
                                .name("Product 1")
                                .unitPrice(new BigDecimal("50.00"))
                                .quantity(10)
                                .createdAt(LocalDateTime.now())
                                .updatedAt(LocalDateTime.now())
                                .build();

                testProduct2 = Product.builder()
                                .id(2L)
                                .name("Product 2")
                                .unitPrice(new BigDecimal("75.00"))
                                .quantity(5)
                                .createdAt(LocalDateTime.now())
                                .updatedAt(LocalDateTime.now())
                                .build();

                // Create order request
                orderRequest = OrderCreateRequest.builder()
                                .userId(1L)
                                .idempotencyKey(testIdempotencyKey)
                                .items(Arrays.asList(
                                                OrderItemRequest.builder()
                                                                .productId(1L)
                                                                .quantity(2)
                                                                .build(),
                                                OrderItemRequest.builder()
                                                                .productId(2L)
                                                                .quantity(1)
                                                                .build()))
                                .build();

                // Create test order
                testOrder = Order.builder()
                                .id(1L)
                                .user(testUser)
                                .totalAmount(new BigDecimal("175.00"))
                                .status(OrderStatus.PENDING)
                                .createdAt(LocalDateTime.now())
                                .updatedAt(LocalDateTime.now())
                                .build();

                // Create order response
                orderResponse = OrderResponse.builder()
                                .orderId(1L)
                                .userId(1L)
                                .totalAmount(new BigDecimal("175.00"))
                                .status(OrderStatus.PENDING.name())
                                .createdAt(LocalDateTime.now())
                                .build();
        }

        @Test
        void testCreateOrderSuccess() {
                // Arrange - if this method gets called with this input, return this output
                when(idempotencyService.get("orders", "create", testIdempotencyKey, OrderResponse.class))
                                .thenReturn(null);
                when(idempotencyService.tryStart("orders", "create", testIdempotencyKey)).thenReturn(true);
                when(userRepository.findById(1L)).thenReturn(Optional.of(testUser));
                when(productRepository.findAllById(Arrays.asList(1L, 2L)))
                                .thenReturn(Arrays.asList(testProduct1, testProduct2));
                when(productRepository.decrementStockIfAvailable(eq(1L), eq(2), any(LocalDateTime.class)))
                                .thenReturn(1);
                when(productRepository.decrementStockIfAvailable(eq(2L), eq(1), any(LocalDateTime.class)))
                                .thenReturn(1);
                when(orderFactory.createOrder(eq(testUser), any(), any(), eq(testIdempotencyKey)))
                                .thenReturn(testOrder);
                when(orderRepository.save(testOrder)).thenReturn(testOrder);
                when(orderMapper.toOrderResponse(testOrder)).thenReturn(orderResponse);
                doNothing().when(idempotencyService).save("orders", "create", testIdempotencyKey,
                                orderResponse);
                doNothing().when(orderEventPublisher).publishOrderCreated(any());

                // Act - Call the actual service method with real input.
                OrderResponse result = orderService.createOrder(orderRequest);

                // Assert - Did the method return what you expected?
                assertNotNull(result);
                assertEquals(orderResponse.getOrderId(), result.getOrderId());
                assertEquals(orderResponse.getUserId(), result.getUserId());
                assertEquals(orderResponse.getTotalAmount(), result.getTotalAmount());
                assertEquals(orderResponse.getStatus(), result.getStatus());

                /*
                 * Say someone accidentally deletes orderRepository.save(order) from the
                 * service.
                 * The method still returns a response — because
                 * orderMapper.toOrderResponse(testOrder) is mocked to return orderResponse
                 * regardless.
                 * So your assert passes — result looks correct, all fields match.
                 * But verify(orderRepository).save(testOrder) fails — because save was never
                 * actually called.
                 */
                // Verify interactions - checking the journey.
                verify(idempotencyService).get("orders", "create", testIdempotencyKey,
                                OrderResponse.class);
                verify(idempotencyService).tryStart("orders", "create", testIdempotencyKey);
                verify(userRepository).findById(1L);
                verify(productRepository).findAllById(Arrays.asList(1L, 2L));
                verify(productRepository).decrementStockIfAvailable(eq(1L), eq(2), any(LocalDateTime.class));
                verify(productRepository).decrementStockIfAvailable(eq(2L), eq(1), any(LocalDateTime.class));
                verify(orderFactory).createOrder(eq(testUser), any(), any(), eq(testIdempotencyKey));
                verify(orderRepository).save(testOrder);
                verify(orderMapper).toOrderResponse(testOrder);
                verify(idempotencyService).save("orders", "create", testIdempotencyKey, orderResponse);
        }

        @Test
        void testCreateOrderUserNotFound() {
                // Arrange
                when(idempotencyService.get("orders", "create", testIdempotencyKey, OrderResponse.class))
                                .thenReturn(null);
                when(idempotencyService.tryStart("orders", "create", testIdempotencyKey)).thenReturn(true);
                doNothing().when(idempotencyService).clear("orders", "create", testIdempotencyKey);
                when(userRepository.findById(1L)).thenReturn(Optional.empty());

                // Act & Assert
                ResourceNotFoundException exception = assertThrows(
                                ResourceNotFoundException.class,
                                () -> orderService.createOrder(orderRequest));

                assertTrue(exception.getMessage().contains("User"));
                assertTrue(exception.getMessage().contains("id"));
                assertTrue(exception.getMessage().contains("1"));

                // Verify interactions
                verify(idempotencyService).get("orders", "create", testIdempotencyKey,
                                OrderResponse.class);
                verify(idempotencyService).tryStart("orders", "create", testIdempotencyKey);
                verify(idempotencyService).clear("orders", "create", testIdempotencyKey);
                verify(userRepository).findById(1L);
                verify(productRepository, never()).findAllById(any());
                verify(orderFactory, never()).createOrder(any(), any(), any(), any());
                verify(orderRepository, never()).save(any());
                verify(orderMapper, never()).toOrderResponse(any());
        }

        @Test
        void testCreateOrderProductsNotFound() {
                // Arrange
                when(idempotencyService.get("orders", "create", testIdempotencyKey, OrderResponse.class))
                                .thenReturn(null);
                when(idempotencyService.tryStart("orders", "create", testIdempotencyKey)).thenReturn(true);
                doNothing().when(idempotencyService).clear("orders", "create", testIdempotencyKey);
                when(userRepository.findById(1L)).thenReturn(Optional.of(testUser));
                when(productRepository.findAllById(Arrays.asList(1L, 2L)))
                                .thenReturn(Arrays.asList(testProduct1));

                // Act & Assert
                assertThrows(
                                RuntimeException.class,
                                () -> orderService.createOrder(orderRequest));

                // Verify — factory and save should never be reached
                verify(idempotencyService).get("orders", "create", testIdempotencyKey,
                                OrderResponse.class);
                verify(idempotencyService).tryStart("orders", "create", testIdempotencyKey);
                verify(idempotencyService).clear("orders", "create", testIdempotencyKey);
                verify(userRepository).findById(1L);
                verify(productRepository).findAllById(Arrays.asList(1L, 2L));
                verify(orderFactory, never()).createOrder(any(), any(), any(), any());
                verify(orderRepository, never()).save(any());
                verify(orderMapper, never()).toOrderResponse(any());
        }

        @Test
        void testGetOrdersByUserIdSuccess() {
                // Arrange
                List<Order> orders = Arrays.asList(testOrder);
                when(orderRepository.findByUserId(1L)).thenReturn(orders);
                when(orderMapper.toOrderResponse(testOrder)).thenReturn(orderResponse);

                // Act
                List<OrderResponse> result = orderService.getOrdersByUserId(1L);

                // Assert
                assertNotNull(result);
                assertEquals(1, result.size());
                assertEquals(orderResponse.getOrderId(), result.get(0).getOrderId());

                // Verify interactions
                verify(orderRepository).findByUserId(1L);
                verify(orderMapper).toOrderResponse(testOrder);
        }

        @Test
        void testGetOrdersByUserIdNoOrders() {
                // Arrange
                when(orderRepository.findByUserId(999L)).thenReturn(Arrays.asList());

                // Act
                List<OrderResponse> result = orderService.getOrdersByUserId(999L);

                // Assert
                assertNotNull(result);
                assertTrue(result.isEmpty());

                // Verify interactions
                verify(orderRepository).findByUserId(999L);
                verify(orderMapper, never()).toOrderResponse(any());
        }

        @Test
        void testGetOrderItemsByOrderIdSuccess() {
                // Arrange
                OrderItem orderItem1 = OrderItem.builder()
                                .id(1L)
                                .order(testOrder)
                                .product(testProduct1)
                                .quantity(2)
                                .unitPrice(new BigDecimal("50.00"))
                                .build();

                OrderItem orderItem2 = OrderItem.builder()
                                .id(2L)
                                .order(testOrder)
                                .product(testProduct2)
                                .quantity(1)
                                .unitPrice(new BigDecimal("75.00"))
                                .build();

                List<OrderItem> orderItems = Arrays.asList(orderItem1, orderItem2);
                when(orderItemRepository.findByOrderId(1L)).thenReturn(orderItems);

                // Act
                List<com.hk.ordersservice.dto.OrderItemResponse> result = orderService.getOrderItemsByOrderId(1L);

                // Assert
                assertNotNull(result);
                assertEquals(2, result.size());

                assertEquals(1L, result.get(0).getProductId());
                assertEquals(2, result.get(0).getQuantity());
                assertEquals(new BigDecimal("50.00"), result.get(0).getUnitPrice());

                assertEquals(2L, result.get(1).getProductId());
                assertEquals(1, result.get(1).getQuantity());
                assertEquals(new BigDecimal("75.00"), result.get(1).getUnitPrice());

                // Verify interactions
                verify(orderItemRepository).findByOrderId(1L);
        }

        @Test
        void testGetOrderItemsByOrderIdNoItems() {
                // Arrange
                when(orderItemRepository.findByOrderId(999L)).thenReturn(Arrays.asList());

                // Act
                List<com.hk.ordersservice.dto.OrderItemResponse> result = orderService.getOrderItemsByOrderId(999L);

                // Assert
                assertNotNull(result);
                assertTrue(result.isEmpty());

                // Verify interactions
                verify(orderItemRepository).findByOrderId(999L);
        }

        @Test
        void testCreateOrderInsufficientStock() {
                // Arrange - Create order request with quantity that exceeds available stock
                OrderCreateRequest insufficientStockRequest = OrderCreateRequest.builder()
                                .userId(1L)
                                .idempotencyKey(testIdempotencyKey)
                                .items(Arrays.asList(
                                                OrderItemRequest.builder()
                                                                .productId(2L) // Product 2 has only 5 quantity
                                                                .quantity(10) // Requesting 10, but only 5 available
                                                                .build()))
                                .build();

                when(idempotencyService.get("orders", "create", testIdempotencyKey, OrderResponse.class))
                                .thenReturn(null);
                when(idempotencyService.tryStart("orders", "create", testIdempotencyKey)).thenReturn(true);
                doNothing().when(idempotencyService).clear("orders", "create", testIdempotencyKey);
                when(userRepository.findById(1L)).thenReturn(Optional.of(testUser));
                when(productRepository.findAllById(Arrays.asList(2L)))
                                .thenReturn(Arrays.asList(testProduct2));

                // Act & Assert
                InsufficientStockException exception = assertThrows(
                                InsufficientStockException.class,
                                () -> orderService.createOrder(insufficientStockRequest));

                assertTrue(exception.getMessage().contains("Insufficient stock"));
                assertTrue(exception.getMessage().contains("Product 2"));
                assertTrue(exception.getMessage().contains("10"));
                assertTrue(exception.getMessage().contains("5"));

                // Verify interactions
                verify(idempotencyService).get("orders", "create", testIdempotencyKey,
                                OrderResponse.class);
                verify(idempotencyService).tryStart("orders", "create", testIdempotencyKey);
                verify(idempotencyService).clear("orders", "create", testIdempotencyKey);
                verify(userRepository).findById(1L);
                verify(productRepository).findAllById(Arrays.asList(2L));
                verify(orderFactory, never()).createOrder(any(), any(), any(), any());
                verify(orderRepository, never()).save(any());
                verify(productRepository, never()).save(any(Product.class));
        }

        @Test
        void testCreateOrderStockDecrementSuccess() {
                // Arrange
                when(idempotencyService.get("orders", "create", testIdempotencyKey, OrderResponse.class))
                                .thenReturn(null);
                when(idempotencyService.tryStart("orders", "create", testIdempotencyKey)).thenReturn(true);
                when(userRepository.findById(1L)).thenReturn(Optional.of(testUser));
                when(productRepository.findAllById(Arrays.asList(1L, 2L)))
                                .thenReturn(Arrays.asList(testProduct1, testProduct2));
                when(productRepository.decrementStockIfAvailable(eq(1L), eq(2), any(LocalDateTime.class)))
                                .thenReturn(1);
                when(productRepository.decrementStockIfAvailable(eq(2L), eq(1), any(LocalDateTime.class)))
                                .thenReturn(1);
                when(orderFactory.createOrder(eq(testUser), any(), any(), eq(testIdempotencyKey)))
                                .thenReturn(testOrder);
                when(orderRepository.save(testOrder)).thenReturn(testOrder);
                when(orderMapper.toOrderResponse(testOrder)).thenReturn(orderResponse);
                doNothing().when(idempotencyService).save("orders", "create", testIdempotencyKey,
                                orderResponse);
                doNothing().when(orderEventPublisher).publishOrderCreated(any());

                // Act
                OrderResponse result = orderService.createOrder(orderRequest);

                // Assert
                assertNotNull(result);

                // Verify atomic stock updates were used and entity save() was skipped
                verify(productRepository).decrementStockIfAvailable(eq(1L), eq(2), any(LocalDateTime.class));
                verify(productRepository).decrementStockIfAvailable(eq(2L), eq(1), any(LocalDateTime.class));
                verify(productRepository, never()).save(any(Product.class));
        }

        @Test
        void testCreateOrderDecrementsStockInSortedProductIdOrder() {
                OrderCreateRequest reverseOrderRequest = OrderCreateRequest.builder()
                                .userId(1L)
                                .idempotencyKey(testIdempotencyKey)
                                .items(Arrays.asList(
                                                OrderItemRequest.builder().productId(2L).quantity(1).build(),
                                                OrderItemRequest.builder().productId(1L).quantity(2).build()))
                                .build();

                when(idempotencyService.get("orders", "create", testIdempotencyKey, OrderResponse.class))
                                .thenReturn(null);
                when(idempotencyService.tryStart("orders", "create", testIdempotencyKey)).thenReturn(true);
                when(userRepository.findById(1L)).thenReturn(Optional.of(testUser));
                when(productRepository.findAllById(Arrays.asList(1L, 2L)))
                                .thenReturn(Arrays.asList(testProduct1, testProduct2));
                when(productRepository.decrementStockIfAvailable(anyLong(), anyInt(), any(LocalDateTime.class)))
                                .thenReturn(1);
                when(orderFactory.createOrder(eq(testUser), any(), any(), eq(testIdempotencyKey)))
                                .thenReturn(testOrder);
                when(orderRepository.save(testOrder)).thenReturn(testOrder);
                when(orderMapper.toOrderResponse(testOrder)).thenReturn(orderResponse);
                doNothing().when(idempotencyService).save("orders", "create", testIdempotencyKey, orderResponse);
                doNothing().when(orderEventPublisher).publishOrderCreated(any());

                orderService.createOrder(reverseOrderRequest);

                InOrder inOrder = inOrder(productRepository);
                inOrder.verify(productRepository).decrementStockIfAvailable(eq(1L), eq(2), any(LocalDateTime.class));
                inOrder.verify(productRepository).decrementStockIfAvailable(eq(2L), eq(1), any(LocalDateTime.class));
        }

        @Test
        void testCreateOrderMergesDuplicateProductItemsBeforeDecrement() {
                OrderCreateRequest duplicateProductRequest = OrderCreateRequest.builder()
                                .userId(1L)
                                .idempotencyKey(testIdempotencyKey)
                                .items(Arrays.asList(
                                                OrderItemRequest.builder().productId(1L).quantity(2).build(),
                                                OrderItemRequest.builder().productId(1L).quantity(3).build()))
                                .build();

                when(idempotencyService.get("orders", "create", testIdempotencyKey, OrderResponse.class))
                                .thenReturn(null);
                when(idempotencyService.tryStart("orders", "create", testIdempotencyKey)).thenReturn(true);
                when(userRepository.findById(1L)).thenReturn(Optional.of(testUser));
                when(productRepository.findAllById(Arrays.asList(1L)))
                                .thenReturn(Arrays.asList(testProduct1));
                when(productRepository.decrementStockIfAvailable(eq(1L), eq(5), any(LocalDateTime.class)))
                                .thenReturn(1);
                when(orderFactory.createOrder(eq(testUser), any(), any(), eq(testIdempotencyKey)))
                                .thenReturn(testOrder);
                when(orderRepository.save(testOrder)).thenReturn(testOrder);
                when(orderMapper.toOrderResponse(testOrder)).thenReturn(orderResponse);
                doNothing().when(idempotencyService).save("orders", "create", testIdempotencyKey, orderResponse);
                doNothing().when(orderEventPublisher).publishOrderCreated(any());

                orderService.createOrder(duplicateProductRequest);

                verify(productRepository, times(1))
                                .decrementStockIfAvailable(eq(1L), eq(5), any(LocalDateTime.class));
        }

        @Test
        void testCreateOrderAtomicDecrementRaceLostThrowsInsufficientStock() {
                when(idempotencyService.get("orders", "create", testIdempotencyKey, OrderResponse.class))
                                .thenReturn(null);
                when(idempotencyService.tryStart("orders", "create", testIdempotencyKey)).thenReturn(true);
                doNothing().when(idempotencyService).clear("orders", "create", testIdempotencyKey);
                when(userRepository.findById(1L)).thenReturn(Optional.of(testUser));
                when(productRepository.findAllById(Arrays.asList(1L, 2L)))
                                .thenReturn(Arrays.asList(testProduct1, testProduct2));
                when(orderFactory.createOrder(eq(testUser), any(), any(), eq(testIdempotencyKey)))
                                .thenReturn(testOrder);
                when(orderRepository.save(testOrder)).thenReturn(testOrder);
                when(orderMapper.toOrderResponse(testOrder)).thenReturn(orderResponse);
                doNothing().when(orderEventPublisher).publishOrderCreated(any());
                when(productRepository.decrementStockIfAvailable(eq(1L), eq(2), any(LocalDateTime.class)))
                                .thenReturn(0);
                when(productRepository.findQuantityById(1L)).thenReturn(Optional.of(1));

                InsufficientStockException exception = assertThrows(
                                InsufficientStockException.class,
                                () -> orderService.createOrder(orderRequest));

                assertTrue(exception.getMessage().contains("Product 1"));
                assertTrue(exception.getMessage().contains("Available: 1"));
                verify(idempotencyService).clear("orders", "create", testIdempotencyKey);
                verify(idempotencyService, never()).save(any(), any(), any(), any());
        }

        @Test
        void testCreateOrderWithExistingIdempotencyKey() {
                // Arrange
                when(idempotencyService.get("orders", "create", testIdempotencyKey, OrderResponse.class))
                                .thenReturn(orderResponse);

                // Act
                OrderResponse result = orderService.createOrder(orderRequest);

                // Assert
                assertNotNull(result);
                assertEquals(orderResponse.getOrderId(), result.getOrderId());

                // Verify that order creation was skipped
                verify(idempotencyService).get("orders", "create", testIdempotencyKey,
                                OrderResponse.class);
                verify(userRepository, never()).findById(any());
                verify(productRepository, never()).findAllById(any());
                verify(orderFactory, never()).createOrder(any(), any(), any(), any());
                verify(orderRepository, never()).save(any());
                verify(idempotencyService, never()).save(any(), any(), any(), any());
        }

        @Test
        void testCreateOrderIdempotencyKeyRaceCondition() {
                // Arrange - simulate: no cached result yet, lock already taken, result appears
                // on second check
                when(idempotencyService.get("orders", "create", testIdempotencyKey, OrderResponse.class))
                                .thenReturn(null) // first call: no cached result yet
                                .thenReturn(orderResponse); // second call: concurrent thread finished
                when(idempotencyService.tryStart("orders", "create", testIdempotencyKey)).thenReturn(false);
                // createOrder() {
                // get() ← Mockito returns null (1st call)
                // tryStart() ← Mockito returns false
                // get() ← Mockito returns orderResponse (2nd call)
                // }

                // Act
                OrderResponse result = orderService.createOrder(orderRequest); // irl 2 createOrder calls

                // Assert
                assertNotNull(result);
                assertEquals(orderResponse.getOrderId(), result.getOrderId());

                // Verify only idempotency interactions — business logic never reached
                verify(idempotencyService, times(2)).get("orders", "create", testIdempotencyKey, OrderResponse.class); // get
                                                                                                                       // called
                                                                                                                       // twice
                verify(idempotencyService).tryStart("orders", "create", testIdempotencyKey);
                verifyNoInteractions(userRepository, productRepository, orderFactory, orderRepository);
        }

        @Test
        void testCreateOrderFallsBackToDbLookupWhenRedisFailsOpen() {
                when(idempotencyService.get("orders", "create", testIdempotencyKey, OrderResponse.class))
                                .thenReturn(null);
                when(idempotencyService.tryStart("orders", "create", testIdempotencyKey)).thenReturn(true);
                when(orderRepository.findByIdempotencyKey(testIdempotencyKey)).thenReturn(Optional.of(testOrder));
                when(orderMapper.toOrderResponse(testOrder)).thenReturn(orderResponse);

                OrderResponse result = orderService.createOrder(orderRequest);

                assertEquals(orderResponse.getOrderId(), result.getOrderId());
                verify(orderRepository).findByIdempotencyKey(testIdempotencyKey);
                verify(idempotencyService).save("orders", "create", testIdempotencyKey, orderResponse);
                verifyNoInteractions(userRepository, productRepository, orderFactory, orderEventPublisher);
                verify(orderRepository, never()).save(any());
        }

        @Test
        void testCreateOrderRecoversFromConcurrentDuplicateKeyInsertInDb() {
                when(idempotencyService.get("orders", "create", testIdempotencyKey, OrderResponse.class))
                                .thenReturn(null);
                when(idempotencyService.tryStart("orders", "create", testIdempotencyKey)).thenReturn(true);
                when(orderRepository.findByIdempotencyKey(testIdempotencyKey))
                                .thenReturn(Optional.empty())
                                .thenReturn(Optional.of(testOrder));
                when(userRepository.findById(1L)).thenReturn(Optional.of(testUser));
                when(productRepository.findAllById(Arrays.asList(1L, 2L)))
                                .thenReturn(Arrays.asList(testProduct1, testProduct2));
                when(orderFactory.createOrder(eq(testUser), any(), any(), eq(testIdempotencyKey)))
                                .thenReturn(testOrder);
                when(orderRepository.save(testOrder))
                                .thenThrow(new DataIntegrityViolationException("uk_orders_idempotency_key"));
                when(orderMapper.toOrderResponse(testOrder)).thenReturn(orderResponse);

                OrderResponse result = orderService.createOrder(orderRequest);

                assertEquals(orderResponse.getOrderId(), result.getOrderId());
                verify(orderRepository, times(2)).findByIdempotencyKey(testIdempotencyKey);
                verify(idempotencyService).save("orders", "create", testIdempotencyKey, orderResponse);
                verify(idempotencyService, never()).clear(any(), any(), any());
                verifyNoInteractions(orderEventPublisher);
        }

        @Test
        void testCreateOrderRethrowsNonIdempotencyDataIntegrityViolationAndClearsLock() {
                when(idempotencyService.get("orders", "create", testIdempotencyKey, OrderResponse.class))
                                .thenReturn(null);
                when(idempotencyService.tryStart("orders", "create", testIdempotencyKey)).thenReturn(true);
                when(orderRepository.findByIdempotencyKey(testIdempotencyKey)).thenReturn(Optional.empty());
                when(userRepository.findById(1L)).thenReturn(Optional.of(testUser));
                when(productRepository.findAllById(Arrays.asList(1L, 2L)))
                                .thenReturn(Arrays.asList(testProduct1, testProduct2));
                when(orderFactory.createOrder(eq(testUser), any(), any(), eq(testIdempotencyKey)))
                                .thenReturn(testOrder);
                when(orderRepository.save(testOrder))
                                .thenThrow(new DataIntegrityViolationException("fk_orders_user violation"));

                assertThrows(DataIntegrityViolationException.class, () -> orderService.createOrder(orderRequest));

                verify(idempotencyService).clear("orders", "create", testIdempotencyKey);
                verify(idempotencyService, never()).save(any(), any(), any(), any());
        }
}
