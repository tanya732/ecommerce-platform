package com.learn.ecommerce.messaging.outbox;

import com.learn.ecommerce.messaging.KafkaTopics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.springframework.data.domain.PageRequest;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

/**
 * Does the actual "drain a batch and mark published" work in its own
 * transaction. Separated from OutboxPoller because @Transactional only applies
 * when a method is called through the Spring proxy — and the poller invokes
 * this via a normal bean reference, so the proxy (and thus the transaction)
 * kicks in. (A self-invocation inside OutboxPoller would silently NOT be
 * transactional.)
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class OutboxRelay {

    private final OutboxRepository outboxRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;

    private static final int BATCH_SIZE = 100;

    @Transactional
    public void publishBatch() {
        List<OutboxEvent> batch = outboxRepository.findUnpublished(PageRequest.of(0, BATCH_SIZE));
        if (batch.isEmpty()) return;

        for (OutboxEvent event : batch) {
            // Key = aggregateId (orderId) → same partition → ordered per order.
            ProducerRecord<String, String> record = new ProducerRecord<>(
                    KafkaTopics.ORDER_EVENTS, event.getAggregateId(), event.getPayload());
            // Headers carry routing/dedupe metadata out-of-band from the body so
            // consumers can switch on type and dedupe without parsing the payload.
            record.headers().add(new RecordHeader("eventType",
                    event.getEventType().getBytes(StandardCharsets.UTF_8)));
            record.headers().add(new RecordHeader("eventId",
                    event.getEventId().getBytes(StandardCharsets.UTF_8)));
            kafkaTemplate.send(record);
            event.setPublished(true);
            event.setPublishedAt(Instant.now());
        }
        // Block until the broker acks, so we don't mark rows published for sends
        // that haven't actually been accepted.
        kafkaTemplate.flush();
        log.debug("Published {} outbox events", batch.size());
    }
}
