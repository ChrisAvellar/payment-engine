package dev.ledger.payments.outbox;

import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class OutboxRepository {

    record Message(long id, String topic, String messageKey, String payload) {
    }

    private static final long RELAY_LOCK = 7_001;

    private final JdbcClient jdbc;
    private final JsonMapper json;

    OutboxRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** MANDATORY: an event written outside the business transaction would defeat the pattern. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void add(String topic, String key, Object event) {
        jdbc.sql("INSERT INTO outbox (topic, message_key, payload) VALUES (?, ?, ?)")
                .params(topic, key, json.writeValueAsString(event)).update();
    }

    public long countPending() {
        return jdbc.sql("SELECT count(*) FROM outbox WHERE published_at IS NULL").query(Long.class).single();
    }

    /** One relay at a time across all instances. Released when the transaction ends, even on a crash. */
    boolean tryLockRelay() {
        return jdbc.sql("SELECT pg_try_advisory_xact_lock(?)").param(RELAY_LOCK).query(Boolean.class).single();
    }

    List<Message> nextPending(int limit) {
        return jdbc.sql("""
                SELECT id, topic, message_key, payload FROM outbox
                WHERE published_at IS NULL ORDER BY id LIMIT ?""")
                .param(limit).query(Message.class).list();
    }

    void markPublished(List<Long> ids) {
        jdbc.sql("UPDATE outbox SET published_at = now() WHERE id IN (:ids)").param("ids", ids).update();
    }
}
