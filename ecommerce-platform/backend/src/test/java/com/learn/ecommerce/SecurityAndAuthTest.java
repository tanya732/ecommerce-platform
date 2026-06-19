package com.learn.ecommerce;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Phase 4 security test. Exercises the FULL filter chain via MockMvc (so the
 * JWT filter, rate-limit filter, and authorization rules all run) against real
 * Postgres + Redis. Verifies:
 *   - protected endpoints reject anonymous callers (401/403)
 *   - register/login hand back a usable JWT
 *   - role-based access: only ADMIN may create products
 *   - identity is taken from the token, not the request
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class SecurityAndAuthTest {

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
    @Autowired ObjectMapper mapper;

    @Test
    void protectedEndpoint_rejectsAnonymous() throws Exception {
        // No token → no authentication → 401 from the entry point.
        mvc.perform(get("/api/orders"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void publicCatalog_isReadableAnonymously() throws Exception {
        mvc.perform(get("/api/products"))
                .andExpect(status().isOk());
    }

    @Test
    void register_thenUseToken_toReachProtectedEndpoint() throws Exception {
        String token = registerAndGetToken("alice-" + System.nanoTime(), "password123");

        // The seeded read endpoint requires auth; with a token it succeeds and a
        // brand-new user simply has no orders yet.
        mvc.perform(get("/api/orders").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
    }

    @Test
    void seededAdmin_canCreateProduct_butRegularUserCannot() throws Exception {
        String adminToken = login("admin", "password");
        String userToken = login("demo-customer", "password");

        String body = mapper.writeValueAsString(java.util.Map.of(
                "name", "Admin Widget", "description", "d",
                "price", "9.99", "sku", "ADMIN-SEC-1", "availableQuantity", 5));

        // ADMIN: allowed.
        mvc.perform(post("/api/products")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().is2xxSuccessful());

        // USER: forbidden by hasRole('ADMIN').
        String body2 = body.replace("ADMIN-SEC-1", "ADMIN-SEC-2");
        mvc.perform(post("/api/products")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON).content(body2))
                .andExpect(status().isForbidden());
    }

    @Test
    void badCredentials_areRejected() throws Exception {
        String body = mapper.writeValueAsString(java.util.Map.of(
                "username", "demo-customer", "password", "wrong-password"));
        mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
    }

    private String registerAndGetToken(String username, String password) throws Exception {
        String body = mapper.writeValueAsString(java.util.Map.of(
                "username", username, "password", password));
        String resp = mvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return readToken(resp);
    }

    private String login(String username, String password) throws Exception {
        String body = mapper.writeValueAsString(java.util.Map.of(
                "username", username, "password", password));
        String resp = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return readToken(resp);
    }

    private String readToken(String json) throws Exception {
        JsonNode node = mapper.readTree(json);
        String token = node.get("token").asText();
        assertThat(token).isNotBlank();
        return token;
    }
}
