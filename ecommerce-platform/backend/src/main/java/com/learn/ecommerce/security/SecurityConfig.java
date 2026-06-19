package com.learn.ecommerce.security;

import com.learn.ecommerce.ratelimit.RateLimitFilter;
import com.learn.ecommerce.ratelimit.RateLimiterService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.http.HttpStatus;

/**
 * The heart of Phase 4. Defines:
 *   - PasswordEncoder (BCrypt) used for hashing & verifying passwords.
 *   - AuthenticationManager wired to our UserDetailsService + encoder.
 *   - A STATELESS filter chain (no HTTP session — identity comes from the JWT
 *     on every request), with the JWT filter and then the rate-limit filter
 *     inserted ahead of the username/password filter.
 *   - URL-level authorization rules.
 *
 * @EnableMethodSecurity turns on @PreAuthorize for fine-grained, per-method
 * rules (used for order-ownership checks).
 */
@Configuration
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtService jwtService;
    private final AppUserDetailsService userDetailsService;
    private final RateLimiterService rateLimiterService;

    @Bean
    public PasswordEncoder passwordEncoder() {
        // BCrypt: salted, slow-by-design hash. Never store plaintext or fast
        // hashes (MD5/SHA) for passwords.
        return new BCryptPasswordEncoder();
    }

    @Bean
    public AuthenticationManager authenticationManager() {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider();
        provider.setUserDetailsService(userDetailsService);
        provider.setPasswordEncoder(passwordEncoder());
        return new org.springframework.security.authentication.ProviderManager(provider);
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        var jwtFilter = new JwtAuthenticationFilter(jwtService);
        var rateLimitFilter = new RateLimitFilter(rateLimiterService);

        http
                // CSRF protection is for cookie/session auth; we use stateless
                // bearer tokens, so it's not applicable and is disabled.
                .csrf(AbstractHttpConfigurer::disable)
                // No server-side sessions — every request authenticates via JWT.
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        // Public: auth endpoints and the product catalog (browsing
                        // doesn't require login).
                        .requestMatchers("/api/auth/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/products/**").permitAll()
                        // Observability endpoints stay open for scrapers (Phase 5).
                        .requestMatchers("/actuator/**").permitAll()
                        // Only admins may create products.
                        .requestMatchers(HttpMethod.POST, "/api/products/**").hasRole("ADMIN")
                        // Everything else (orders, order-views) requires login.
                        .anyRequest().authenticated())
                // For a token API the right answer to "no/invalid credentials" is
                // 401, not Spring's default 403. (Authorization failures for an
                // authenticated-but-wrong-role user still surface as 403.)
                .exceptionHandling(ex -> ex.authenticationEntryPoint(
                        new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                // Order matters: establish identity (JWT) first, then enforce the
                // rate limit (which reads that identity), then the normal chain.
                .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(rateLimitFilter, JwtAuthenticationFilter.class);

        return http.build();
    }
}
