package com.learn.ecommerce.messaging.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.SneakyThrows;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Appends an event to the outbox. Intended to be called from WITHIN an existing
 * service transaction (e.g. OrderService.placeOrder), so the outbox insert
 * commits atomically with the business state change. No @Transactional here on
 * purpose — it must join the caller's transaction.
 */
@Component
@RequiredArgsConstructor
public class OutboxAppender {

    private final OutboxRepository outboxRepository;
    private final ObjectMapper objectMapper;

    /**
     * @param eventId  unique id for this event (also the consumer dedupe key)
     * @param payload  the event record; serialized to JSON for storage
     */
    @SneakyThrows
    public void append(String aggregateType, String aggregateId, String eventType,
                       String eventId, Object payload) {
        String json = toJson(payload);
        OutboxEvent event = OutboxEvent.builder()
                .eventId(eventId)
                .aggregateType(aggregateType)
                .aggregateId(aggregateId)
                .eventType(eventType)
                .payload(json)
                .published(false)
                .build();
        outboxRepository.save(event);
    }

    public static String newEventId() {
        return UUID.randomUUID().toString();
    }

    private String toJson(Object payload) throws JsonProcessingException {
        return objectMapper.writeValueAsString(payload);
    }
}
