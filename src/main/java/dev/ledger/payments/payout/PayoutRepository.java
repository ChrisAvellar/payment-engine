package dev.ledger.payments.payout;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class PayoutRepository {

    private static final String COLUMNS =
            "id, account_id, destination, amount, currency, status, reason, attempts, created_at, finished_at";

    private final JdbcClient jdbc;

    PayoutRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Empty means the key already belongs to another payout. */
    Optional<Payout> insertIfNew(String key, UUID account, String destination, long amount, String currency) {
        return jdbc.sql("""
                INSERT INTO payouts (id, idempotency_key, account_id, destination, amount, currency)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT (idempotency_key) DO NOTHING RETURNING\s""" + COLUMNS)
                .params(UUID.randomUUID(), key, account, destination, amount, currency)
                .query(Payout.class).optional();
    }

    Payout getByKey(String key) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM payouts WHERE idempotency_key = ?")
                .param(key).query(Payout.class).single();
    }

    Optional<Payout> find(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM payouts WHERE id = ?")
                .param(id).query(Payout.class).optional();
    }

    /**
     * Takes payouts that are due and hides them from other workers for the length of the lease.
     * If this worker dies, they become due again by themselves.
     */
    List<Payout> claimDue(int limit, Duration lease) {
        return jdbc.sql("""
                UPDATE payouts SET attempts = attempts + 1, next_attempt_at = now() + ? * interval '1 millisecond'
                WHERE id IN (SELECT id FROM payouts WHERE status = 'PENDING' AND next_attempt_at <= now()
                             ORDER BY next_attempt_at LIMIT ? FOR UPDATE SKIP LOCKED)
                RETURNING\s""" + COLUMNS)
                .params(lease.toMillis(), limit).query(Payout.class).list();
    }

    void retryIn(UUID id, Duration delay) {
        jdbc.sql("UPDATE payouts SET next_attempt_at = now() + ? * interval '1 millisecond' WHERE id = ? AND status = 'PENDING'")
                .params(delay.toMillis(), id).update();
    }

    /** @return false when the payout already had a final status, which never changes */
    boolean finish(UUID id, Payout.Status status, String reason) {
        return jdbc.sql("""
                UPDATE payouts SET status = ?, reason = ?, finished_at = now()
                WHERE id = ? AND status = 'PENDING'""")
                .params(status.name(), reason, id).update() == 1;
    }

    double oldestPendingSeconds() {
        return jdbc.sql("""
                SELECT coalesce(extract(epoch FROM now() - min(created_at)), 0)::float8
                FROM payouts WHERE status = 'PENDING'""").query(Double.class).single();
    }
}
