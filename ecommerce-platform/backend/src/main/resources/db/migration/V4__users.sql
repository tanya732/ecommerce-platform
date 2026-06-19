-- V4: application users for authentication (Phase 4).
-- Passwords are stored as BCrypt hashes only.

CREATE TABLE users (
    id            BIGSERIAL PRIMARY KEY,
    username      VARCHAR(255) NOT NULL UNIQUE,
    password_hash VARCHAR(255) NOT NULL,
    role          VARCHAR(32)  NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL
);

-- Seed an admin and a regular user so the app is usable immediately.
-- Both passwords are "password" hashed with BCrypt (strength 10).
-- CHANGE THESE in any real deployment.
INSERT INTO users (username, password_hash, role, created_at) VALUES
    ('admin', '$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy', 'ADMIN', now()),
    ('demo-customer', '$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy', 'USER', now());
