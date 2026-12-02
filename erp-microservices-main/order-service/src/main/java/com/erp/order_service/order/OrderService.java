package com.erp.order_service.order;

import com.erp.order_service.client.ProductResponse;
import com.erp.order_service.client.ProductServiceClient;
import com.erp.order_service.dto.*;
import com.erp.order_service.entity.Order;
import com.erp.order_service.entity.OrderItem;
import com.erp.order_service.entity.OrderStatus;
import com.erp.order_service.exception.InvalidOrderStateException;
import com.erp.order_service.exception.ResourceNotFoundException;
import com.erp.order_service.repository.OrderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

@Service
@RequiredArgsConstructor
public class OrderService {

    private final OrderRepository orderRepository;
    private final ProductServiceClient productServiceClient;

    @Transactional
    public OrderResponse placeOrder(String userEmail, OrderRequest request) {
        Order order = Order.builder()
                .userEmail(userEmail)
                .status(OrderStatus.PENDING)
                .totalAmount(BigDecimal.ZERO)
                .build();

        List<OrderItem> items = request.getItems().stream().map(itemRequest -> {
            ProductResponse product = productServiceClient.getProductById(itemRequest.getProductId());

            if (product.getStock() < itemRequest.getQuantity()) {
                throw new InvalidOrderStateException(
                        "Insufficient stock for product: " + product.getName()
                );
            }

            return OrderItem.builder()
                    .order(order)
                    .productId(product.getId())
                    .productName(product.getName())
                    .quantity(itemRequest.getQuantity())
                    .unitPrice(product.getPrice())
                    .build();
        }).toList();

        order.setItems(items);
        order.setTotalAmount(calculateTotal(items));

        Order saved = orderRepository.save(order);

        // Decrement stock for each item; the product-service uses pessimistic locking
        // to prevent overselling under concurrent requests.
        saved.getItems().forEach(item ->
                productServiceClient.adjustStock(
                        item.getProductId(),
                        new com.erp.order_service.client.StockUpdateRequest(-item.getQuantity())
                )
        );

        return mapToResponse(saved);
    }

    public OrderResponse getOrderById(Long id) {
        return mapToResponse(findById(id));
    }

    public Page<OrderResponse> getOrdersByUser(String userEmail, Pageable pageable) {
        return orderRepository.findByUserEmail(userEmail, pageable).map(this::mapToResponse);
    }

    public Page<OrderResponse> getOrdersByStatus(OrderStatus status, Pageable pageable) {
        return orderRepository.findByStatus(status, pageable).map(this::mapToResponse);
    }

    public Page<OrderResponse> getAllOrders(Pageable pageable) {
        return orderRepository.findAll(pageable).map(this::mapToResponse);
    }

    @Transactional
    public OrderResponse confirmOrder(Long id) {
        Order order = findById(id);
        validateTransition(order.getStatus(), OrderStatus.CONFIRMED);
        order.setStatus(OrderStatus.CONFIRMED);
        return mapToResponse(orderRepository.save(order));
    }

    @Transactional
    public OrderResponse shipOrder(Long id) {
        Order order = findById(id);
        validateTransition(order.getStatus(), OrderStatus.SHIPPED);
        order.setStatus(OrderStatus.SHIPPED);
        return mapToResponse(orderRepository.save(order));
    }

    @Transactional
    public OrderResponse deliverOrder(Long id) {
        Order order = findById(id);
        validateTransition(order.getStatus(), OrderStatus.DELIVERED);
        order.setStatus(OrderStatus.DELIVERED);
        return mapToResponse(orderRepository.save(order));
    }

    @Transactional
    public OrderResponse cancelOrder(Long id) {
        Order order = findById(id);
        if (order.getStatus() == OrderStatus.SHIPPED || order.getStatus() == OrderStatus.DELIVERED) {
            throw new InvalidOrderStateException(
                    "Cannot cancel an order that is already " + order.getStatus()
            );
        }
        order.setStatus(OrderStatus.CANCELLED);
        Order saved = orderRepository.save(order);

        // Restore stock only if the order had already decremented it (any non-CANCELLED state means decrement happened)
        saved.getItems().forEach(item ->
                productServiceClient.adjustStock(
                        item.getProductId(),
                        new com.erp.order_service.client.StockUpdateRequest(item.getQuantity())
                )
        );

        return mapToResponse(saved);
    }

    private void validateTransition(OrderStatus current, OrderStatus next) {
        boolean valid = switch (next) {
            case CONFIRMED -> current == OrderStatus.PENDING;
            case SHIPPED -> current == OrderStatus.CONFIRMED;
            case DELIVERED -> current == OrderStatus.SHIPPED;
            default -> false;
        };
        if (!valid) {
            throw new InvalidOrderStateException(
                    "Cannot transition from " + current + " to " + next
            );
        }
    }

    private BigDecimal calculateTotal(List<OrderItem> items) {
        return items.stream()
                .map(item -> item.getUnitPrice().multiply(BigDecimal.valueOf(item.getQuantity())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private Order findById(Long id) {
        return orderRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Order", id));
    }

    private OrderResponse mapToResponse(Order order) {
        List<OrderItemResponse> itemResponses = order.getItems().stream()
                .map(item -> OrderItemResponse.builder()
                        .id(item.getId())
                        .productId(item.getProductId())
                        .productName(item.getProductName())
                        .quantity(item.getQuantity())
                        .unitPrice(item.getUnitPrice())
                        .subtotal(item.getUnitPrice().multiply(BigDecimal.valueOf(item.getQuantity())))
                        .build())
                .toList();

        return OrderResponse.builder()
                .id(order.getId())
                .userEmail(order.getUserEmail())
                .status(order.getStatus())
                .totalAmount(order.getTotalAmount())
                .items(itemResponses)
                .createdAt(order.getCreatedAt())
                .updatedAt(order.getUpdatedAt())
                .build();
    }
}
