package com.learn.ecommerce.product.dto;

import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Request/response DTOs. We never expose JPA entities directly over the API:
 * it decouples the wire contract from the persistence model and avoids lazy-
 * loading surprises during JSON serialization.
 */
public class ProductDtos {

    public record CreateProductRequest(
            @NotBlank String name,
            String description,
            @NotNull @DecimalMin("0.0") BigDecimal price,
            @NotBlank String sku,
            @Min(0) int initialQuantity
    ) {}

    public record ProductResponse(
            Long id,
            String name,
            String description,
            BigDecimal price,
            String sku,
            int availableQuantity,
            Instant createdAt
    ) {}
}
