package com.learn.ecommerce.order;

import com.learn.ecommerce.common.idempotency.IdempotencyService;
import com.learn.ecommerce.order.dto.OrderDtos.*;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * All identity is taken from the authenticated principal (the JWT subject set
 * by JwtAuthenticationFilter), never from the request body or query string.
 * That's what stops one user from placing or reading orders as another.
 */
@RestController
@RequestMapping("/api/orders")
@RequiredArgsConstructor
public class OrderController {

    private final OrderService orderService;
    private final IdempotencyService idempotencyService;

    /**
     * Placing an order is not naturally idempotent, so we guard it with an
     * Idempotency-Key. If the header is present, identical retries return the
     * same order instead of creating duplicates. The header is optional here so
     * the API stays easy to explore, but production clients should always send
     * it for write operations.
     *
     * The customer is the authenticated user — the body only carries line items.
     */
    @PostMapping
    public ResponseEntity<OrderResponse> place(
            @Valid @RequestBody CreateOrderRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            Authentication auth) {

        String customerId = auth.getName();

        OrderResponse response = (idempotencyKey == null || idempotencyKey.isBlank())
                ? orderService.placeOrder(customerId, req)
                : idempotencyService.execute(idempotencyKey, OrderResponse.class,
                        () -> orderService.placeOrder(customerId, req));

        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @GetMapping("/{id}")
    public OrderResponse get(@PathVariable Long id, Authentication auth) {
        return orderService.findById(id, auth.getName(), isAdmin(auth));
    }

    /**
     * Lists orders for the current user. An admin may pass ?customerId=... to
     * view anyone's orders; a regular user's parameter is ignored and they only
     * ever see their own.
     */
    @GetMapping
    public List<OrderResponse> byCustomer(
            @RequestParam(required = false) String customerId,
            Authentication auth) {
        String target = (isAdmin(auth) && customerId != null && !customerId.isBlank())
                ? customerId
                : auth.getName();
        return orderService.findByCustomer(target);
    }

    private boolean isAdmin(Authentication auth) {
        return auth.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch("ROLE_ADMIN"::equals);
    }
}
