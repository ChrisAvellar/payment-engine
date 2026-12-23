package dev.ledger.payments.transfer;

import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class TransferRepository {

    private static final String COLUMNS =
            "id, idempotency_key, from_account, to_account, amount, currency, created_at";

    private final JdbcClient jdbc;

    TransferRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Claims the idempotency key. Empty means another transfer already owns it. If that other
     * transaction is still running, Postgres makes this insert wait for its outcome.
     */
    Optional<Transfer> insertIfNew(String key, UUID from, UUID to, long amount, String currency) {
        return jdbc.sql("""
                INSERT INTO transfers (id, idempotency_key, from_account, to_account, amount, currency)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT (idempotency_key) DO NOTHING RETURNING\s""" + COLUMNS)
                .params(UUID.randomUUID(), key, from, to, amount, currency)
                .query(Transfer.class).optional();
    }

    Transfer getByKey(String key) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM transfers WHERE idempotency_key = ?")
                .param(key).query(Transfer.class).single();
    }

    Optional<Transfer> find(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM transfers WHERE id = ?")
                .param(id).query(Transfer.class).optional();
    }

    void addEntry(UUID transferId, UUID accountId, long amount, long balanceAfter) {
        jdbc.sql("""
                INSERT INTO ledger_entries (transfer_id, account_id, amount, balance_after)
                VALUES (?, ?, ?, ?)""")
                .params(transferId, accountId, amount, balanceAfter).update();
    }
}
