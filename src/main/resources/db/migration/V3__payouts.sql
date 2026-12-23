-- Money on its way to an external bank is parked in a clearing account, so it is never
-- in two places nor in none: the customer cannot spend it and the books still balance.
DROP INDEX one_system_account_per_currency;
CREATE UNIQUE INDEX one_system_account_per_role ON accounts (currency, owner) WHERE system;

INSERT INTO accounts (id, owner, currency, system) VALUES
    ('00000000-0000-0000-0001-000000000986', 'payouts-clearing', 'BRL', true),
    ('00000000-0000-0000-0001-000000000840', 'payouts-clearing', 'USD', true);

-- Unlike external-cash, clearing can only release what it received.
ALTER TABLE accounts ADD CONSTRAINT clearing_not_negative
    CHECK (NOT system OR owner <> 'payouts-clearing' OR balance >= 0);

CREATE TABLE payouts (
    id              uuid        PRIMARY KEY,
    idempotency_key text        NOT NULL UNIQUE,
    account_id      uuid        NOT NULL REFERENCES accounts,
    destination     text        NOT NULL,
    amount          bigint      NOT NULL CHECK (amount > 0),
    currency        char(3)     NOT NULL,
    status          text        NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'COMPLETED', 'REFUNDED')),
    reason          text,
    attempts        int         NOT NULL DEFAULT 0,
    next_attempt_at timestamptz NOT NULL DEFAULT now(),
    created_at      timestamptz NOT NULL DEFAULT now(),
    finished_at     timestamptz
);

CREATE INDEX payouts_pending ON payouts (next_attempt_at) WHERE status = 'PENDING';
