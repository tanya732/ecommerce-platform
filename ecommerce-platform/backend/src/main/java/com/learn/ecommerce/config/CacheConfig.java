package com.learn.ecommerce.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.GenericJackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;

import java.time.Duration;
import java.util.Map;

/**
 * Configures Spring's cache abstraction to use Redis.
 *
 * Why a custom config instead of defaults? Two reasons:
 *  1. Values are stored as JSON (readable in redis-cli, language-neutral) rather
 *     than Java's binary serialization.
 *  2. Different caches get different TTLs. A product detail can be stale for a
 *     few minutes; a product *list* changes more often, so it expires sooner.
 *
 * Cache names referenced here are used by @Cacheable/@CacheEvict in services.
 */
@Configuration
@EnableCaching
public class CacheConfig {

    public static final String PRODUCT_CACHE = "products";       // single product by id
    public static final String PRODUCT_LIST_CACHE = "productList"; // full catalog listing

    @Bean
    public RedisCacheManager cacheManager(RedisConnectionFactory connectionFactory, ObjectMapper objectMapper) {
        GenericJackson2JsonRedisSerializer jsonSerializer =
                new GenericJackson2JsonRedisSerializer(objectMapper);

        RedisCacheConfiguration base = RedisCacheConfiguration.defaultCacheConfig()
                .disableCachingNullValues()
                .serializeValuesWith(RedisSerializationContext.SerializationPair.fromSerializer(jsonSerializer));

        Map<String, RedisCacheConfiguration> perCache = Map.of(
                PRODUCT_CACHE, base.entryTtl(Duration.ofMinutes(10)),
                PRODUCT_LIST_CACHE, base.entryTtl(Duration.ofMinutes(2))
        );

        return RedisCacheManager.builder(connectionFactory)
                .cacheDefaults(base.entryTtl(Duration.ofMinutes(10)))
                .withInitialCacheConfigurations(perCache)
                .build();
    }
}
