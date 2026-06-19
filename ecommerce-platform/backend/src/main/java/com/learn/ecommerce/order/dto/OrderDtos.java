package com.learn.ecommerce.order.dto;

import com.learn.ecommerce.order.OrderStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public class OrderDtos {

    public record OrderLineRequest(
            @NotNull Long productId,
            @Min(1) int quantity
    ) {}

    // customerId is intentionally NOT in the request body: it's derived from the
    // authenticated JWT subject so a user can only order as themselves.
    public record CreateOrderRequest(
            @NotEmpty @Valid List<OrderLineRequest> items
    ) {}

    public record OrderLineResponse(
            Long productId,
            int quantity,
            BigDecimal unitPrice
    ) {}

    public record OrderResponse(
            Long id,
            String customerId,
            OrderStatus status,
            BigDecimal totalAmount,
            List<OrderLineResponse> items,
            Instant createdAt
    ) {}
}
