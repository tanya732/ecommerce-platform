package com.learn.ecommerce.config;

import io.micrometer.core.aop.TimedAspect;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.aop.ObservedAspect;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Phase 5 wiring for application-level observability.
 *
 * Spring Boot already auto-configures the Prometheus registry, HTTP server
 * metrics, and tracing. What it does NOT enable by default are the AOP aspects
 * that make the @Observed and @Timed annotations work — so we register them
 * here. With these beans present:
 *
 *   @Observed(name="...")  on a method → one span (Zipkin) + one timer (Prometheus)
 *   @Timed("...")          on a method → a timer (Prometheus) only
 *
 * This is how we instrument business operations (e.g. placing an order) without
 * scattering manual timer code through the services.
 */
@Configuration
public class ObservabilityConfig {

    @Bean
    public ObservedAspect observedAspect(ObservationRegistry observationRegistry) {
        return new ObservedAspect(observationRegistry);
    }

    @Bean
    public TimedAspect timedAspect(MeterRegistry meterRegistry) {
        return new TimedAspect(meterRegistry);
    }
}
