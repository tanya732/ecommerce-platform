package com.learn.ecommerce.order.projection;

import com.learn.ecommerce.common.exception.ApiExceptions;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * READ side of CQRS. These endpoints serve the denormalized MongoDB view, kept
 * up to date asynchronously by OrderProjectionConsumer. Contrast with
 * OrderController, which is the WRITE side backed by Postgres.
 *
 * Note the path: /api/order-views. The Phase-1 /api/orders endpoints still read
 * straight from Postgres (strongly consistent). These read-model endpoints are
 * eventually consistent but scale independently and need no joins.
 *
 * Identity comes from the authenticated principal — same ownership rules as the
 * write side: a regular user only sees their own orders; an admin may target any
 * customer. We mirror the write side's "throw NotFound rather than Forbidden" so
 * the read model can't be used to probe whether another customer's order exists.
 */
@RestController
@RequestMapping("/api/order-views")
@RequiredArgsConstructor
public class OrderViewController {

    private final OrderViewRepository orderViewRepository;

    @GetMapping
    public List<OrderView> byCustomer(
            @RequestParam(required = false) String customerId,
            Authentication auth) {
        String target = (isAdmin(auth) && customerId != null && !customerId.isBlank())
                ? customerId
                : auth.getName();
        return orderViewRepository.findByCustomerIdOrderByPlacedAtDesc(target);
    }

    @GetMapping("/{orderId}")
    public OrderView byId(@PathVariable String orderId, Authentication auth) {
        OrderView view = orderViewRepository.findById(orderId)
                .orElseThrow(() -> new ApiExceptions.NotFoundException("Order not found: " + orderId));
        if (!isAdmin(auth) && !view.getCustomerId().equals(auth.getName())) {
            throw new ApiExceptions.NotFoundException("Order not found: " + orderId);
        }
        return view;
    }

    private boolean isAdmin(Authentication auth) {
        return auth.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch("ROLE_ADMIN"::equals);
    }
}
