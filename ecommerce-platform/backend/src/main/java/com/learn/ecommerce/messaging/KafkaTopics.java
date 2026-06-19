package com.learn.ecommerce.messaging;

/** Central place for topic names so producers and consumers can't drift. */
public final class KafkaTopics {
    private KafkaTopics() {}

    // A single topic carries all order lifecycle events. They share a key
    // (orderId) so per-order ordering is preserved within a partition.
    public static final String ORDER_EVENTS = "orders.events";
}
