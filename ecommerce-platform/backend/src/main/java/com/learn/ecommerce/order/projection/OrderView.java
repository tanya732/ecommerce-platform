package com.learn.ecommerce.order.projection;

import lombok.*;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * The CQRS READ MODEL, stored in MongoDB.
 *
 * WHY A SEPARATE READ MODEL (CQRS = Command Query Responsibility Segregation)?
 *   The write side (Postgres) is normalized for correctness: orders, items,
 *   inventory in separate tables with foreign keys and transactions. But the
 *   "show me a customer's order history" query joins several tables every time.
 *
 *   The read side denormalizes that into a single self-contained document per
 *   order — exactly the shape the UI needs, no joins. It's updated
 *   asynchronously by projecting domain events. This lets reads scale
 *   independently of writes and lets each store be tuned for its job.
 *
 * TRADE-OFF: eventual consistency. After an order is placed there's a brief
 * window before the projection catches up. That's acceptable for an order-
 * history view and is the central lesson of event-driven read models.
 */
@Document(collection = "order_views")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor @Builder
public class OrderView {

    @Id
    private String id; // store the orderId as the document id

    @Indexed
    private String customerId; // indexed: we query order history by customer

    private String status;

    private BigDecimal totalAmount;

    private List<Line> items;

    private Instant placedAt;

    private Instant lastUpdatedAt;

    @Getter @Setter
    @NoArgsConstructor @AllArgsConstructor @Builder
    public static class Line {
        private Long productId;
        private int quantity;
        private BigDecimal unitPrice;
    }
}
