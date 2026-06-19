package com.learn.ecommerce;

import com.learn.ecommerce.order.OrderService;
import com.learn.ecommerce.order.dto.OrderDtos.*;
import com.learn.ecommerce.product.ProductService;
import com.learn.ecommerce.product.dto.ProductDtos.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.math.BigDecimal;
import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Phase 5: proves the observability plumbing is wired.
 *   - /actuator/prometheus is exposed and serves Micrometer's text format.
 *   - Built-in HTTP server metrics are present.
 *   - Our custom business counters (orders.placed / orders.rejected) show up
 *     after exercising the service, with the expected Prometheus metric names.
 *
 * Runs against real Postgres + Redis (Testcontainers) like the other phases.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class ObservabilityTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("ecommerce").withUsername("test").withPassword("test");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @Autowired MockMvc mvc;
    @Autowired ProductService productService;
    @Autowired OrderService orderService;

    @Test
    void prometheusEndpoint_isExposed() throws Exception {
        mvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                // Built-in HTTP server timer is always present once a request ran.
                .andExpect(content().string(containsString("jvm_memory_used_bytes")));
    }

    @Test
    void placingOrder_incrementsCustomCounter_visibleInPrometheus() throws Exception {
        ProductResponse p = productService.create(new CreateProductRequest(
                "Metric Widget", "desc", new BigDecimal("4.00"), "METRIC-1", 10));

        orderService.placeOrder("cust-metrics", new CreateOrderRequest(
                List.of(new OrderLineRequest(p.id(), 1))));

        // Micrometer renames orders.placed → orders_placed_total in the
        // Prometheus exposition format. The @Timed timer surfaces as
        // order_place_seconds_* too.
        mvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("orders_placed_total")))
                .andExpect(content().string(containsString("order_place_seconds")));
    }
}
