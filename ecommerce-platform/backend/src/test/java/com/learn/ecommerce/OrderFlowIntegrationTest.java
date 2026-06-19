package com.learn.ecommerce;

import com.learn.ecommerce.order.OrderService;
import com.learn.ecommerce.order.OrderStatus;
import com.learn.ecommerce.order.dto.OrderDtos.*;
import com.learn.ecommerce.product.ProductService;
import com.learn.ecommerce.product.dto.ProductDtos.*;
import com.learn.ecommerce.common.exception.ApiExceptions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.*;

/**
 * Runs against a REAL Postgres (Testcontainers), not a mock or H2. This catches
 * schema/migration mismatches and locking behaviour that an in-memory DB hides.
 */
@SpringBootTest
@Testcontainers
class OrderFlowIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("ecommerce").withUsername("test").withPassword("test");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired ProductService productService;
    @Autowired OrderService orderService;

    @Test
    void placeOrder_decrementsStock_andComputesTotal() {
        ProductResponse p = productService.create(new CreateProductRequest(
                "Test Widget", "desc", new BigDecimal("10.00"), "TEST-SKU-1", 5));

        OrderResponse order = orderService.placeOrder("cust-1", new CreateOrderRequest(
                List.of(new OrderLineRequest(p.id(), 2))));

        assertThat(order.status()).isEqualTo(OrderStatus.PENDING);
        assertThat(order.totalAmount()).isEqualByComparingTo("20.00");
        assertThat(productService.findById(p.id()).availableQuantity()).isEqualTo(3);
    }

    @Test
    void placeOrder_rejectsWhenInsufficientStock() {
        ProductResponse p = productService.create(new CreateProductRequest(
                "Scarce", "desc", new BigDecimal("5.00"), "TEST-SKU-2", 1));

        assertThatThrownBy(() -> orderService.placeOrder("cust-2", new CreateOrderRequest(
                List.of(new OrderLineRequest(p.id(), 99)))))
                .isInstanceOf(ApiExceptions.InsufficientStockException.class);

        // Rolled back: stock untouched.
        assertThat(productService.findById(p.id()).availableQuantity()).isEqualTo(1);
    }
}
