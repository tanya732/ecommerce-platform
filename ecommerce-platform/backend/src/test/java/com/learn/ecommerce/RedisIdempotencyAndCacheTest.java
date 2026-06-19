package com.learn.ecommerce;

import com.learn.ecommerce.common.idempotency.IdempotencyService;
import com.learn.ecommerce.config.CacheConfig;
import com.learn.ecommerce.order.OrderService;
import com.learn.ecommerce.order.dto.OrderDtos.*;
import com.learn.ecommerce.product.ProductService;
import com.learn.ecommerce.product.dto.ProductDtos.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.CacheManager;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Phase 2 integration test against REAL Postgres + Redis containers.
 * Verifies (a) idempotent order placement and (b) cache eviction on order.
 */
@SpringBootTest
@Testcontainers
class RedisIdempotencyAndCacheTest {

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

    @Autowired ProductService productService;
    @Autowired OrderService orderService;
    @Autowired IdempotencyService idempotencyService;
    @Autowired CacheManager cacheManager;

    @Test
    void sameIdempotencyKey_returnsSameOrder_withoutDoubleSelling() {
        ProductResponse p = productService.create(new CreateProductRequest(
                "Idem Widget", "desc", new BigDecimal("10.00"), "IDEM-1", 10));

        String key = UUID.randomUUID().toString();
        CreateOrderRequest req = new CreateOrderRequest(
                List.of(new OrderLineRequest(p.id(), 3)));

        OrderResponse first = idempotencyService.execute(key, OrderResponse.class,
                () -> orderService.placeOrder("cust-idem", req));
        OrderResponse second = idempotencyService.execute(key, OrderResponse.class,
                () -> orderService.placeOrder("cust-idem", req));

        // Same order id returned; the operation ran only once.
        assertThat(second.id()).isEqualTo(first.id());
        // Stock decremented by 3 once, not 6.
        assertThat(productService.findById(p.id()).availableQuantity()).isEqualTo(7);
    }

    @Test
    void placingOrder_evictsProductCache() {
        ProductResponse p = productService.create(new CreateProductRequest(
                "Cache Widget", "desc", new BigDecimal("5.00"), "CACHE-1", 8));

        // Prime the cache.
        productService.findById(p.id());
        assertThat(cacheManager.getCache(CacheConfig.PRODUCT_CACHE).get(p.id())).isNotNull();

        orderService.placeOrder("cust-cache", new CreateOrderRequest(
                List.of(new OrderLineRequest(p.id(), 1))));

        // Entry evicted, so the next read reflects real stock (7).
        assertThat(cacheManager.getCache(CacheConfig.PRODUCT_CACHE).get(p.id())).isNull();
        assertThat(productService.findById(p.id()).availableQuantity()).isEqualTo(7);
    }
}
