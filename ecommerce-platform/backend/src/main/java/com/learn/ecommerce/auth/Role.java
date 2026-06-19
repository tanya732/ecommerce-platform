package com.learn.ecommerce.auth;

/**
 * Coarse-grained roles. Spring Security expects authorities; we map these to the
 * "ROLE_" prefixed authorities convention (ROLE_USER, ROLE_ADMIN) in the
 * UserDetails adapter.
 *
 *   USER  — can browse, place orders, and see their own orders.
 *   ADMIN — can additionally manage the catalog (create products).
 */
public enum Role {
    USER,
    ADMIN
}
