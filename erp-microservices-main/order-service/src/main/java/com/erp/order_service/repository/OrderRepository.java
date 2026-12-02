package com.erp.order_service.repository;

import com.erp.order_service.entity.Order;
import com.erp.order_service.entity.OrderStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OrderRepository extends JpaRepository<Order, Long> {

    Page<Order> findByUserEmail(String userEmail, Pageable pageable);

    Page<Order> findByStatus(OrderStatus status, Pageable pageable);
}
