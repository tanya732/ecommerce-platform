package com.learn.ecommerce.auth;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/**
 * Application user. The password is stored ONLY as a BCrypt hash — never
 * plaintext, never reversible. `username` doubles as the customerId used by the
 * order domain, tying authentication to order ownership.
 */
@Entity
@Table(name = "users")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor @Builder
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private String username;

    @Column(nullable = false)
    private String passwordHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Role role;

    @Column(nullable = false)
    private Instant createdAt;

    @PrePersist
    void onCreate() {
        if (createdAt == null) createdAt = Instant.now();
        if (role == null) role = Role.USER;
    }
}
