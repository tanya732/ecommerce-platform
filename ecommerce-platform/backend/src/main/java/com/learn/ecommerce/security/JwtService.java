package com.learn.ecommerce.security;

import com.learn.ecommerce.auth.Role;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;

/**
 * Issues and verifies JSON Web Tokens (HS256).
 *
 * WHY JWT / STATELESS AUTH
 *   A JWT is a signed, self-contained token: it carries the subject (username)
 *   and role as claims, and a signature the server can verify without any
 *   server-side session store. That's what makes the API horizontally scalable
 *   — any instance can validate any token (Phase 6 runs many instances). The
 *   cost is that tokens can't be trivially revoked before they expire, which is
 *   why we keep them short-lived.
 *
 * WHAT'S SIGNED, NOT ENCRYPTED
 *   The payload is base64, not secret. Never put sensitive data in a JWT. The
 *   signature only guarantees integrity/authenticity, not confidentiality.
 */
@Service
public class JwtService {

    private final SecretKey key;
    private final long ttlMinutes;
    private final String issuer;

    public JwtService(
            @Value("${app.security.jwt.secret}") String secret,
            @Value("${app.security.jwt.access-token-ttl-minutes}") long ttlMinutes,
            @Value("${app.security.jwt.issuer}") String issuer) {
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.ttlMinutes = ttlMinutes;
        this.issuer = issuer;
    }

    public String issueToken(String username, Role role) {
        Instant now = Instant.now();
        Instant exp = now.plusSeconds(ttlMinutes * 60);
        return Jwts.builder()
                .issuer(issuer)
                .subject(username)
                .claim("role", role.name())
                .issuedAt(Date.from(now))
                .expiration(Date.from(exp))
                .signWith(key)
                .compact();
    }

    /** Parses and verifies the signature + expiry; throws if invalid. */
    public Claims parse(String token) {
        return Jwts.parser()
                .verifyWith(key)
                .requireIssuer(issuer)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    public long getTtlMinutes() {
        return ttlMinutes;
    }
}
