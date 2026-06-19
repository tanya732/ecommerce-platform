package com.learn.ecommerce.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.learn.ecommerce.messaging.KafkaTopics;
import com.learn.ecommerce.messaging.ProcessedEventGuard;
import com.learn.ecommerce.messaging.event.OrderEvents;
import lombok.RequiredArgsConstructor;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

/**
 * The async "business processing" side. Reacts to ORDER_PLACED by confirming
 * the order (PENDING → CONFIRMED). In a real system this is where you'd reserve
 * payment, run fraud checks, etc. — work you deliberately do OUT of the request
 * path so the POST returns immediately.
 *
 * KEY PATTERNS shown here:
 *   - Manual offset ack: we acknowledge only AFTER successful processing, so a
 *     crash mid-handler causes redelivery, not silent loss.
 *   - Consumer-side idempotency via ProcessedEventGuard: redelivery is safe.
 *   - Routing on the `eventType` header rather than parsing the body blindly.
 *
 * This consumer and the projection consumer use DIFFERENT group ids so each
 * gets its own copy of every event (fan-out), and tracks dedupe separately.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class OrderProcessingConsumer {

    private final OrderService orderService;
    private final ProcessedEventGuard guard;
    private final ObjectMapper objectMapper;

    private static final String CONSUMER = "order-processor";

    @KafkaListener(
            topics = KafkaTopics.ORDER_EVENTS,
            groupId = "order-processing")
    @SneakyThrows
    public void onEvent(ConsumerRecord<String, String> record, Acknowledgment ack) {
        String eventType = header(record, "eventType");
        String eventId = header(record, "eventId");

        // We only act on ORDER_PLACED here. Ack and ignore everything else so
        // the offset still advances past events we don't care about.
        if (!OrderEvents.Type.ORDER_PLACED.name().equals(eventType)) {
            ack.acknowledge();
            return;
        }

        if (!guard.markIfFirst(CONSUMER, eventId)) {
            log.debug("Skipping duplicate event {}", eventId);
            ack.acknowledge();
            return;
        }

        OrderEvents.OrderPlaced placed =
                objectMapper.readValue(record.value(), OrderEvents.OrderPlaced.class);
        log.info("Processing ORDER_PLACED for order {}", placed.orderId());

        orderService.confirmOrder(placed.orderId());

        // Only now do we advance the offset — processing succeeded.
        ack.acknowledge();
    }

    private String header(ConsumerRecord<String, String> record, String key) {
        var h = record.headers().lastHeader(key);
        return h == null ? null : new String(h.value());
    }
}
