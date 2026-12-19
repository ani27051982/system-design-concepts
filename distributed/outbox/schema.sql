-- Business table + outbox table. Both are written in ONE transaction.
CREATE TABLE IF NOT EXISTS orders (
    id         TEXT PRIMARY KEY,
    total      BIGINT NOT NULL CHECK (total >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS outbox (
    id         BIGSERIAL PRIMARY KEY,      -- the event id consumers dedupe on
    type       TEXT NOT NULL,
    payload    JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    sent_at    TIMESTAMPTZ                 -- NULL = not yet published
);

-- The relay only ever scans unsent rows, in id order.
CREATE INDEX IF NOT EXISTS outbox_unsent_idx ON outbox (id) WHERE sent_at IS NULL;
