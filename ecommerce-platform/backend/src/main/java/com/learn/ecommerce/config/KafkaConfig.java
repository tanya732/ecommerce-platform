package com.learn.ecommerce.config;

import com.learn.ecommerce.messaging.KafkaTopics;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/**
 * Declares topics explicitly instead of relying on broker auto-creation.
 *
 * Partitions = the unit of parallelism AND ordering in Kafka. Within a single
 * partition, order is guaranteed; across partitions it is not. We key messages
 * by orderId, so all events for one order share a partition and are processed
 * in order, while different orders spread across partitions for throughput.
 *
 * 3 partitions here is a learning-friendly default; production sizes this to the
 * target consumer parallelism.
 */
@Configuration
public class KafkaConfig {

    @Bean
    public NewTopic orderEventsTopic() {
        return TopicBuilder.name(KafkaTopics.ORDER_EVENTS)
                .partitions(3)
                .replicas(1) // single-broker dev cluster
                .build();
    }
}
