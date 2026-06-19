-- V1: initial schema. Flyway runs this once and records it in flyway_schema_history.
-- Versioned migrations are how schema changes ship safely to production: every
-- environment applies the same ordered set of scripts in the same order.

CREATE TABLE products (
    id          BIGSERIAL PRIMARY KEY,
    name        VARCHAR(255)  NOT NULL,
    description VARCHAR(2000),
    price       NUMERIC(12,2) NOT NULL,
    sku         VARCHAR(255)  NOT NULL UNIQUE,
    created_at  TIMESTAMPTZ   NOT NULL,
    updated_at  TIMESTAMPTZ   NOT NULL,
    version     BIGINT        NOT NULL DEFAULT 0
);

CREATE TABLE inventory (
    product_id         BIGINT PRIMARY KEY REFERENCES products(id),
    available_quantity INT    NOT NULL DEFAULT 0,
    reserved_quantity  INT    NOT NULL DEFAULT 0,
    version            BIGINT NOT NULL DEFAULT 0
);

CREATE TABLE orders (
    id           BIGSERIAL PRIMARY KEY,
    customer_id  VARCHAR(255)  NOT NULL,
    status       VARCHAR(32)   NOT NULL,
    total_amount NUMERIC(12,2) NOT NULL,
    created_at   TIMESTAMPTZ   NOT NULL,
    version      BIGINT        NOT NULL DEFAULT 0
);

CREATE TABLE order_items (
    id         BIGSERIAL PRIMARY KEY,
    order_id   BIGINT        NOT NULL REFERENCES orders(id),
    product_id BIGINT        NOT NULL REFERENCES products(id),
    quantity   INT           NOT NULL,
    unit_price NUMERIC(12,2) NOT NULL
);

-- Indexes for the access patterns we actually query on.
CREATE INDEX idx_orders_customer ON orders(customer_id, created_at DESC);
CREATE INDEX idx_order_items_order ON order_items(order_id);
