package com.learn.ecommerce.order.projection;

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

import java.time.Instant;

/**
 * Projects order events into the MongoDB read model. Runs in its OWN consumer
 * group ("order-projection") so it receives every event independently of the
 * processing consumer — classic fan-out.
 *
 *   ORDER_PLACED    → upsert a new OrderView (status PENDING)
 *   ORDER_CONFIRMED → update the existing view's status to CONFIRMED
 *
 * Idempotent + manual-ack just like the processing consumer, so redelivery is
 * safe and offsets only advance after a successful Mongo write.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class OrderProjectionConsumer {

    private final OrderViewRepository orderViewRepository;
    private final ProcessedEventGuard guard;
    private final ObjectMapper objectMapper;

    private static final String CONSUMER = "order-projection";

    @KafkaListener(
            topics = KafkaTopics.ORDER_EVENTS,
            groupId = "order-projection")
    @SneakyThrows
    public void onEvent(ConsumerRecord<String, String> record, Acknowledgment ack) {
        String eventType = header(record, "eventType");
        String eventId = header(record, "eventId");

        if (!guard.markIfFirst(CONSUMER, eventId)) {
            log.debug("Projection skipping duplicate event {}", eventId);
            ack.acknowledge();
            return;
        }

        if (OrderEvents.Type.ORDER_PLACED.name().equals(eventType)) {
            projectPlaced(objectMapper.readValue(record.value(), OrderEvents.OrderPlaced.class));
        } else if (OrderEvents.Type.ORDER_CONFIRMED.name().equals(eventType)) {
            projectConfirmed(objectMapper.readValue(record.value(), OrderEvents.OrderConfirmed.class));
        }

        ack.acknowledge();
    }

    private void projectPlaced(OrderEvents.OrderPlaced e) {
        var lines = e.items().stream()
                .map(i -> OrderView.Line.builder()
                        .productId(i.productId()).quantity(i.quantity()).unitPrice(i.unitPrice())
                        .build())
                .toList();
        OrderView view = OrderView.builder()
                .id(String.valueOf(e.orderId()))
                .customerId(e.customerId())
                .status("PENDING")
                .totalAmount(e.totalAmount())
                .items(lines)
                .placedAt(e.occurredAt())
                .lastUpdatedAt(Instant.now())
                .build();
        orderViewRepository.save(view); // save = upsert by _id
        log.info("Projected ORDER_PLACED → OrderView {}", view.getId());
    }

    private void projectConfirmed(OrderEvents.OrderConfirmed e) {
        orderViewRepository.findById(String.valueOf(e.orderId())).ifPresent(view -> {
            view.setStatus("CONFIRMED");
            view.setLastUpdatedAt(Instant.now());
            orderViewRepository.save(view);
            log.info("Projected ORDER_CONFIRMED → OrderView {}", view.getId());
        });
    }

    private String header(ConsumerRecord<String, String> record, String key) {
        var h = record.headers().lastHeader(key);
        return h == null ? null : new String(h.value());
    }
}
