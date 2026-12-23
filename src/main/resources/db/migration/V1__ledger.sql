-- All amounts are integers in minor units (cents). No floating point near money.

CREATE TABLE accounts (
    id         uuid        PRIMARY KEY,
    owner      text        NOT NULL,
    currency   char(3)     NOT NULL,
    balance    bigint      NOT NULL DEFAULT 0,
    -- System accounts represent the outside world; money enters the ledger through them.
    system     boolean     NOT NULL DEFAULT false,
    created_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT balance_not_negative CHECK (system OR balance >= 0)
);

CREATE UNIQUE INDEX one_system_account_per_currency ON accounts (currency) WHERE system;

CREATE TABLE transfers (
    id              uuid        PRIMARY KEY,
    idempotency_key text        NOT NULL UNIQUE,
    from_account    uuid        NOT NULL REFERENCES accounts,
    to_account      uuid        NOT NULL REFERENCES accounts,
    amount          bigint      NOT NULL CHECK (amount > 0),
    currency        char(3)     NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT now(),
    CHECK (from_account <> to_account)
);

CREATE TABLE ledger_entries (
    id            bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    transfer_id   uuid        NOT NULL REFERENCES transfers,
    account_id    uuid        NOT NULL REFERENCES accounts,
    amount        bigint      NOT NULL CHECK (amount <> 0), -- negative = debit, positive = credit
    balance_after bigint      NOT NULL,
    created_at    timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX ledger_entries_by_account ON ledger_entries (account_id, id DESC);
CREATE INDEX ledger_entries_by_transfer ON ledger_entries (transfer_id);

-- The database, not only the application, refuses to commit an unbalanced transfer.
CREATE FUNCTION assert_transfer_balanced() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF (SELECT sum(amount) FROM ledger_entries WHERE transfer_id = NEW.transfer_id) <> 0 THEN
        RAISE EXCEPTION 'transfer % is not balanced', NEW.transfer_id USING ERRCODE = 'check_violation';
    END IF;
    RETURN NULL;
END $$;

CREATE CONSTRAINT TRIGGER transfer_balanced
    AFTER INSERT ON ledger_entries DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION assert_transfer_balanced();

-- History is append-only: mistakes are fixed with a new transfer, never by editing the past.
CREATE FUNCTION reject_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append-only', TG_TABLE_NAME;
END $$;

CREATE TRIGGER ledger_entries_append_only
    BEFORE UPDATE OR DELETE ON ledger_entries
    FOR EACH ROW EXECUTE FUNCTION reject_change();

INSERT INTO accounts (id, owner, currency, system) VALUES
    ('00000000-0000-0000-0000-000000000986', 'external-cash', 'BRL', true),
    ('00000000-0000-0000-0000-000000000840', 'external-cash', 'USD', true);
