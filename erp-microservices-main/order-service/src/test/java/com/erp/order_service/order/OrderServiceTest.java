package com.erp.order_service.order;

import com.erp.order_service.client.ProductResponse;
import com.erp.order_service.client.ProductServiceClient;
import com.erp.order_service.client.StockUpdateRequest;
import com.erp.order_service.dto.OrderItemRequest;
import com.erp.order_service.dto.OrderRequest;
import com.erp.order_service.dto.OrderResponse;
import com.erp.order_service.entity.Order;
import com.erp.order_service.entity.OrderItem;
import com.erp.order_service.entity.OrderStatus;
import com.erp.order_service.exception.InvalidOrderStateException;
import com.erp.order_service.exception.ResourceNotFoundException;
import com.erp.order_service.repository.OrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private ProductServiceClient productServiceClient;

    @InjectMocks
    private OrderService orderService;

    private ProductResponse product;

    @BeforeEach
    void setUp() {
        product = new ProductResponse();
        product.setId(1L);
        product.setName("Widget");
        product.setPrice(new BigDecimal("10.00"));
        product.setStock(100);
    }

    // -------------------------------------------------------------------------
    // placeOrder
    // -------------------------------------------------------------------------

    @Test
    void placeOrder_savesOrderAndDecrementsStock() {
        OrderRequest request = orderRequestWith(1L, 3);
        when(productServiceClient.getProductById(1L)).thenReturn(product);
        when(orderRepository.save(any())).thenAnswer(inv -> {
            Order o = inv.getArgument(0);
            o.setId(42L);
            simulatePrePersist(o);
            return o;
        });

        OrderResponse response = orderService.placeOrder("user@test.com", request);

        assertThat(response.getId()).isEqualTo(42L);
        assertThat(response.getUserEmail()).isEqualTo("user@test.com");
        assertThat(response.getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(response.getTotalAmount()).isEqualByComparingTo("30.00");
        assertThat(response.getItems()).hasSize(1);

        ArgumentCaptor<StockUpdateRequest> stockCaptor = ArgumentCaptor.forClass(StockUpdateRequest.class);
        verify(productServiceClient).adjustStock(eq(1L), stockCaptor.capture());
        assertThat(stockCaptor.getValue().getDelta()).isEqualTo(-3);
    }

    @Test
    void placeOrder_multipleItems_decrementsStockForEach() {
        ProductResponse product2 = new ProductResponse();
        product2.setId(2L);
        product2.setName("Gadget");
        product2.setPrice(new BigDecimal("5.00"));
        product2.setStock(50);

        OrderRequest request = new OrderRequest();
        request.setItems(List.of(itemRequest(1L, 2), itemRequest(2L, 4)));

        when(productServiceClient.getProductById(1L)).thenReturn(product);
        when(productServiceClient.getProductById(2L)).thenReturn(product2);
        when(orderRepository.save(any())).thenAnswer(inv -> {
            Order o = inv.getArgument(0);
            o.setId(1L);
            simulatePrePersist(o);
            return o;
        });

        OrderResponse response = orderService.placeOrder("user@test.com", request);

        assertThat(response.getTotalAmount()).isEqualByComparingTo("40.00"); // 2*10 + 4*5
        verify(productServiceClient).adjustStock(eq(1L), argThat(r -> r.getDelta() == -2));
        verify(productServiceClient).adjustStock(eq(2L), argThat(r -> r.getDelta() == -4));
    }

    @Test
    void placeOrder_insufficientStock_throwsInvalidOrderStateException() {
        product.setStock(2);
        when(productServiceClient.getProductById(1L)).thenReturn(product);

        OrderRequest request = orderRequestWith(1L, 5);

        assertThatThrownBy(() -> orderService.placeOrder("user@test.com", request))
                .isInstanceOf(InvalidOrderStateException.class)
                .hasMessageContaining("Insufficient stock");

        verify(orderRepository, never()).save(any());
        verify(productServiceClient, never()).adjustStock(any(), any());
    }

    // -------------------------------------------------------------------------
    // getOrderById
    // -------------------------------------------------------------------------

    @Test
    void getOrderById_returnsOrder() {
        Order order = buildOrder(1L, OrderStatus.PENDING, "user@test.com");
        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));

        OrderResponse response = orderService.getOrderById(1L);

        assertThat(response.getId()).isEqualTo(1L);
        assertThat(response.getStatus()).isEqualTo(OrderStatus.PENDING);
    }

    @Test
    void getOrderById_notFound_throwsResourceNotFoundException() {
        when(orderRepository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> orderService.getOrderById(99L))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    // -------------------------------------------------------------------------
    // confirmOrder / shipOrder / deliverOrder — state transitions
    // -------------------------------------------------------------------------

    @Test
    void confirmOrder_fromPending_succeeds() {
        Order order = buildOrder(1L, OrderStatus.PENDING, "user@test.com");
        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));
        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        OrderResponse response = orderService.confirmOrder(1L);

        assertThat(response.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
    }

    @Test
    void confirmOrder_fromShipped_throwsInvalidOrderStateException() {
        Order order = buildOrder(1L, OrderStatus.SHIPPED, "user@test.com");
        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));

        assertThatThrownBy(() -> orderService.confirmOrder(1L))
                .isInstanceOf(InvalidOrderStateException.class)
                .hasMessageContaining("Cannot transition");
    }

    @Test
    void shipOrder_fromConfirmed_succeeds() {
        Order order = buildOrder(1L, OrderStatus.CONFIRMED, "user@test.com");
        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));
        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        OrderResponse response = orderService.shipOrder(1L);

        assertThat(response.getStatus()).isEqualTo(OrderStatus.SHIPPED);
    }

    @Test
    void deliverOrder_fromShipped_succeeds() {
        Order order = buildOrder(1L, OrderStatus.SHIPPED, "user@test.com");
        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));
        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        OrderResponse response = orderService.deliverOrder(1L);

        assertThat(response.getStatus()).isEqualTo(OrderStatus.DELIVERED);
    }

    // -------------------------------------------------------------------------
    // cancelOrder
    // -------------------------------------------------------------------------

    @Test
    void cancelOrder_fromPending_cancelsAndRestoresStock() {
        Order order = buildOrder(1L, OrderStatus.PENDING, "user@test.com");
        order.setItems(List.of(buildItem(order, 1L, 3)));
        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));
        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        orderService.cancelOrder(1L);

        ArgumentCaptor<StockUpdateRequest> captor = ArgumentCaptor.forClass(StockUpdateRequest.class);
        verify(productServiceClient).adjustStock(eq(1L), captor.capture());
        assertThat(captor.getValue().getDelta()).isEqualTo(3);
    }

    @Test
    void cancelOrder_fromConfirmed_cancelsAndRestoresStock() {
        Order order = buildOrder(1L, OrderStatus.CONFIRMED, "user@test.com");
        order.setItems(List.of(buildItem(order, 2L, 5)));
        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));
        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        OrderResponse response = orderService.cancelOrder(1L);

        assertThat(response.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        verify(productServiceClient).adjustStock(eq(2L), argThat(r -> r.getDelta() == 5));
    }

    @Test
    void cancelOrder_fromShipped_throwsInvalidOrderStateException() {
        Order order = buildOrder(1L, OrderStatus.SHIPPED, "user@test.com");
        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));

        assertThatThrownBy(() -> orderService.cancelOrder(1L))
                .isInstanceOf(InvalidOrderStateException.class)
                .hasMessageContaining("Cannot cancel");

        verify(orderRepository, never()).save(any());
        verify(productServiceClient, never()).adjustStock(any(), any());
    }

    @Test
    void cancelOrder_fromDelivered_throwsInvalidOrderStateException() {
        Order order = buildOrder(1L, OrderStatus.DELIVERED, "user@test.com");
        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));

        assertThatThrownBy(() -> orderService.cancelOrder(1L))
                .isInstanceOf(InvalidOrderStateException.class);
    }

    // -------------------------------------------------------------------------
    // getOrdersByUser / getOrdersByStatus / getAllOrders
    // -------------------------------------------------------------------------

    @Test
    void getOrdersByUser_returnsOnlyUserOrders() {
        Order order = buildOrder(1L, OrderStatus.PENDING, "user@test.com");
        when(orderRepository.findByUserEmail("user@test.com")).thenReturn(List.of(order));

        List<OrderResponse> results = orderService.getOrdersByUser("user@test.com");

        assertThat(results).hasSize(1);
        assertThat(results.get(0).getUserEmail()).isEqualTo("user@test.com");
    }

    @Test
    void getOrdersByStatus_returnsMatchingOrders() {
        Order order = buildOrder(1L, OrderStatus.CONFIRMED, "user@test.com");
        when(orderRepository.findByStatus(OrderStatus.CONFIRMED)).thenReturn(List.of(order));

        List<OrderResponse> results = orderService.getOrdersByStatus(OrderStatus.CONFIRMED);

        assertThat(results).hasSize(1);
        assertThat(results.get(0).getStatus()).isEqualTo(OrderStatus.CONFIRMED);
    }

    @Test
    void getAllOrders_returnsAll() {
        when(orderRepository.findAll()).thenReturn(List.of(
                buildOrder(1L, OrderStatus.PENDING, "a@test.com"),
                buildOrder(2L, OrderStatus.SHIPPED, "b@test.com")
        ));

        assertThat(orderService.getAllOrders()).hasSize(2);
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private OrderRequest orderRequestWith(Long productId, int quantity) {
        OrderRequest request = new OrderRequest();
        request.setItems(List.of(itemRequest(productId, quantity)));
        return request;
    }

    private OrderItemRequest itemRequest(Long productId, int quantity) {
        OrderItemRequest item = new OrderItemRequest();
        item.setProductId(productId);
        item.setQuantity(quantity);
        return item;
    }

    private Order buildOrder(Long id, OrderStatus status, String email) {
        Order order = Order.builder()
                .userEmail(email)
                .status(status)
                .totalAmount(BigDecimal.ZERO)
                .build();
        order.setId(id);
        simulatePrePersist(order);
        return order;
    }

    private OrderItem buildItem(Order order, Long productId, int quantity) {
        return OrderItem.builder()
                .id(1L)
                .order(order)
                .productId(productId)
                .productName("Widget")
                .quantity(quantity)
                .unitPrice(new BigDecimal("10.00"))
                .build();
    }

    private void simulatePrePersist(Order order) {
        if (order.getCreatedAt() == null) {
            order.setCreatedAt(LocalDateTime.now());
            order.setUpdatedAt(LocalDateTime.now());
        }
    }
}
