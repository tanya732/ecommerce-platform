package com.learn.ecommerce.ratelimit;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import io.github.bucket4j.redis.lettuce.cas.LettuceBasedProxyManager;
import io.lettuce.core.RedisClient;
import io.lettuce.core.codec.ByteArrayCodec;
import io.lettuce.core.codec.RedisCodec;
import io.lettuce.core.codec.StringCodec;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.function.Supplier;

/**
 * Distributed token-bucket rate limiting backed by Redis (Bucket4j + Lettuce).
 *
 * WHY DISTRIBUTED (Redis-backed) buckets
 *   An in-memory bucket only limits one instance. With N instances behind a load
 *   balancer (Phase 6), a client could get N× the intended limit. Storing the
 *   bucket state in Redis means all instances share one counter per client, so
 *   the limit holds globally. We reuse the Redis from Phase 2.
 *
 * TOKEN BUCKET model
 *   Each client key gets a bucket of `capacity` tokens that refills over a
 *   period. Each request consumes one token; if none remain, the request is
 *   rejected with 429. This naturally allows short bursts up to capacity while
 *   bounding the sustained rate.
 *
 * Authenticated users get a more generous bucket than anonymous (IP-based)
 * callers — a common pattern to discourage anonymous abuse while keeping logged
 * in UX smooth.
 */
@Service
public class RateLimiterService {

    private final RedisConnectionFactory connectionFactory;

    @Value("${app.ratelimit.authenticated.capacity}")
    private long authCapacity;
    @Value("${app.ratelimit.authenticated.refill-period-seconds}")
    private long authRefillSeconds;
    @Value("${app.ratelimit.anonymous.capacity}")
    private long anonCapacity;
    @Value("${app.ratelimit.anonymous.refill-period-seconds}")
    private long anonRefillSeconds;

    private ProxyManager<String> proxyManager;

    public RateLimiterService(RedisConnectionFactory connectionFactory) {
        this.connectionFactory = connectionFactory;
    }

    @PostConstruct
    void init() {
        // Pull the underlying Lettuce RedisClient from Spring's connection
        // factory so Bucket4j shares the same Redis as the rest of the app.
        LettuceConnectionFactory lettuce = (LettuceConnectionFactory) connectionFactory;
        RedisClient client = (RedisClient) lettuce.getNativeClient();

        // Bucket4j stores bucket state as bytes keyed by a string.
        RedisCodec<String, byte[]> codec = RedisCodec.of(StringCodec.UTF8, ByteArrayCodec.INSTANCE);

        this.proxyManager = LettuceBasedProxyManager.builderFor(client.connect(codec))
                .withExpirationStrategy(
                        io.github.bucket4j.redis.consts.ExpirationAfterWriteStrategy
                                .basedOnTimeForRefillingBucketUpToMax(Duration.ofMinutes(5)))
                .build();
    }

    /**
     * @return true if the request is allowed (a token was consumed), false if
     *         the client is over its limit and should receive 429.
     */
    public boolean tryConsume(String clientKey, boolean authenticated) {
        Supplier<BucketConfiguration> config = authenticated
                ? this::authenticatedConfig
                : this::anonymousConfig;
        return proxyManager.builder().build(clientKey, config).tryConsume(1);
    }

    private BucketConfiguration authenticatedConfig() {
        return BucketConfiguration.builder()
                .addLimit(Bandwidth.builder().capacity(authCapacity)
                        .refillGreedy(authCapacity, Duration.ofSeconds(authRefillSeconds)).build())
                .build();
    }

    private BucketConfiguration anonymousConfig() {
        return BucketConfiguration.builder()
                .addLimit(Bandwidth.builder().capacity(anonCapacity)
                        .refillGreedy(anonCapacity, Duration.ofSeconds(anonRefillSeconds)).build())
                .build();
    }
}
