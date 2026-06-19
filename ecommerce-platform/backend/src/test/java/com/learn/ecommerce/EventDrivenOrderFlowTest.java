package com.learn.ecommerce;

import com.learn.ecommerce.order.OrderService;
import com.learn.ecommerce.order.dto.OrderDtos.*;
import com.learn.ecommerce.order.projection.OrderView;
import com.learn.ecommerce.order.projection.OrderViewRepository;
import com.learn.ecommerce.product.ProductService;
import com.learn.ecommerce.product.dto.ProductDtos.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.KafkaContainer;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * End-to-end Phase 3 test against REAL Postgres + Redis + Kafka + Mongo.
 *
 * Verifies the whole async pipeline:
 *   placeOrder → outbox → poller → Kafka → processing consumer (CONFIRMED)
 *                                        → projection consumer (Mongo view)
 *
 * Because the flow is asynchronous, we poll with Awaitility rather than
 * asserting immediately — that's the nature of eventual consistency.
 */
@SpringBootTest
@Testcontainers
class EventDrivenOrderFlowTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("ecommerce").withUsername("test").withPassword("test");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    @Container
    static KafkaContainer kafka = new KafkaContainer(DockerImageName.parse("confluentinc/cp-kafka:7.7.1"));

    @Container
    static MongoDBContainer mongo = new MongoDBContainer(DockerImageName.parse("mongo:7"));

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
        registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers);
        registry.add("spring.data.mongodb.uri", mongo::getReplicaSetUrl);
    }

    @Autowired ProductService productService;
    @Autowired OrderService orderService;
    @Autowired OrderViewRepository orderViewRepository;

    @Test
    void placedOrder_flowsThroughKafka_toConfirmedReadModel() {
        ProductResponse p = productService.create(new CreateProductRequest(
                "Event Widget", "desc", new BigDecimal("12.50"), "EVT-1", 20));

        OrderResponse order = orderService.placeOrder("cust-events", new CreateOrderRequest(
                List.of(new OrderLineRequest(p.id(), 2))));

        String viewId = String.valueOf(order.id());

        // Eventually the projection creates the view AND the processing consumer
        // confirms it. Both happen asynchronously via Kafka.
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            Optional<OrderView> view = orderViewRepository.findById(viewId);
            assertThat(view).isPresent();
            assertThat(view.get().getStatus()).isEqualTo("CONFIRMED");
            assertThat(view.get().getTotalAmount()).isEqualByComparingTo("25.00");
        });
    }
}
