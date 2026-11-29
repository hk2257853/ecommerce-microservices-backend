package com.hk.ordersservice.repository;

import com.hk.ordersservice.entity.Order;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface OrderRepository extends JpaRepository<Order, Long> {
    
    @EntityGraph(attributePaths = "user")
    Optional<Order> findByIdempotencyKey(String idempotencyKey);

    List<Order> findByUserId(Long userId);
    
    List<Order> findByStatus(com.hk.ordersservice.entity.OrderStatus status);
    
    @Query("SELECT o FROM Order o WHERE o.user.id = :userId AND o.status = :status")
    List<Order> findByUserIdAndStatus(@Param("userId") Long userId, @Param("status") com.hk.ordersservice.entity.OrderStatus status);
}
