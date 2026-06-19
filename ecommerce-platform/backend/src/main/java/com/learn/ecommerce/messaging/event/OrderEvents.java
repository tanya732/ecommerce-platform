package com.learn.ecommerce.messaging.event;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Domain events emitted onto Kafka. These are the public, versioned contract
 * between the order write-side and every downstream consumer — so they are
 * deliberately plain and self-contained (no JPA entities, no DB ids that only
 * make sense internally beyond the order id).
 *
 * Every event carries:
 *   - eventId : a unique id per event instance, used by consumers to dedupe
 *               (at-least-once delivery means an event can arrive twice).
 *   - orderId : the aggregate id; also used as the Kafka message KEY so all
 *               events for one order land on the same partition and are
 *               therefore processed in order.
 *   - occurredAt : when the event happened (event time, not processing time).
 *
 * `type` is a discriminator so a single topic can carry multiple event kinds
 * and consumers can switch on it.
 */
public class OrderEvents {

    public enum Type { ORDER_PLACED, ORDER_CONFIRMED }

    public record OrderLine(Long productId, int quantity, BigDecimal unitPrice) {}

    public record OrderPlaced(
            String eventId,
            Long orderId,
            String customerId,
            BigDecimal totalAmount,
            List<OrderLine> items,
            Instant occurredAt
    ) {}

    public record OrderConfirmed(
            String eventId,
            Long orderId,
            String customerId,
            Instant occurredAt
    ) {}
}
