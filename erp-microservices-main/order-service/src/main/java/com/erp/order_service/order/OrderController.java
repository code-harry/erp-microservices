package com.erp.order_service.order;

import com.erp.order_service.dto.OrderRequest;
import com.erp.order_service.dto.OrderResponse;
import com.erp.order_service.entity.OrderStatus;
import com.erp.order_service.security.SecurityUtils;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;

@RestController
@RequestMapping("/api/v1/orders")
@SecurityRequirement(name = "bearerAuth")
@RequiredArgsConstructor
public class OrderController {

    private final OrderService orderService;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public OrderResponse placeOrder(
            Principal principal,
            @Valid @RequestBody OrderRequest request) {
        return orderService.placeOrder(principal.getName(), request);
    }

    @GetMapping("/{id}")
    public OrderResponse getOrder(@PathVariable Long id, Authentication auth) {
        OrderResponse order = orderService.getOrderById(id);
        SecurityUtils.requireOwnerOrAdmin(auth, order.getUserEmail());
        return order;
    }

    @GetMapping("/my-orders")
    public Page<OrderResponse> getMyOrders(
            Principal principal,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
        return orderService.getOrdersByUser(principal.getName(), pageable);
    }

    @GetMapping
    public Page<OrderResponse> getAllOrders(
            @RequestParam(required = false) OrderStatus status,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
        if (status != null) {
            return orderService.getOrdersByStatus(status, pageable);
        }
        return orderService.getAllOrders(pageable);
    }

    @PatchMapping("/{id}/confirm")
    public OrderResponse confirmOrder(@PathVariable Long id) {
        return orderService.confirmOrder(id);
    }

    @PatchMapping("/{id}/ship")
    public OrderResponse shipOrder(@PathVariable Long id) {
        return orderService.shipOrder(id);
    }

    @PatchMapping("/{id}/deliver")
    public OrderResponse deliverOrder(@PathVariable Long id) {
        return orderService.deliverOrder(id);
    }

    @PatchMapping("/{id}/cancel")
    public OrderResponse cancelOrder(@PathVariable Long id, Authentication auth) {
        OrderResponse order = orderService.getOrderById(id);
        SecurityUtils.requireOwnerOrAdmin(auth, order.getUserEmail());
        return orderService.cancelOrder(id);
    }
}