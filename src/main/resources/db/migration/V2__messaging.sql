CREATE TABLE outbox (
    id           bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    topic        text        NOT NULL,
    message_key  text        NOT NULL,
    payload      text        NOT NULL,
    created_at   timestamptz NOT NULL DEFAULT now(),
    published_at timestamptz
);

-- Partial index: stays small however many published rows accumulate.
CREATE INDEX outbox_pending ON outbox (id) WHERE published_at IS NULL;

-- Consumer side. Kafka delivers at least once; this table makes the effect happen once.
CREATE TABLE processed_events (
    consumer     text        NOT NULL,
    event_id     uuid        NOT NULL,
    processed_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer, event_id)
);

CREATE TABLE account_activity (
    account_id     uuid   PRIMARY KEY,
    transfers_in   bigint NOT NULL DEFAULT 0,
    transfers_out  bigint NOT NULL DEFAULT 0,
    total_received bigint NOT NULL DEFAULT 0,
    total_sent     bigint NOT NULL DEFAULT 0
);
