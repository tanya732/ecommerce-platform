-- V3: transactional outbox table (Phase 3).
-- Events are inserted here in the SAME transaction as the business write, then
-- relayed to Kafka by OutboxPoller. This avoids the dual-write problem between
-- Postgres and Kafka.

CREATE TABLE outbox_events (
    id             BIGSERIAL PRIMARY KEY,
    event_id       VARCHAR(64)  NOT NULL UNIQUE,
    aggregate_type VARCHAR(64)  NOT NULL,
    aggregate_id   VARCHAR(64)  NOT NULL,
    event_type     VARCHAR(64)  NOT NULL,
    payload        TEXT         NOT NULL,
    published      BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at     TIMESTAMPTZ  NOT NULL,
    published_at   TIMESTAMPTZ
);

-- The poller's hot query is "unpublished events, oldest first". A partial index
-- on unpublished rows keeps it fast even as the published history grows.
CREATE INDEX idx_outbox_unpublished ON outbox_events (id) WHERE published = FALSE;
