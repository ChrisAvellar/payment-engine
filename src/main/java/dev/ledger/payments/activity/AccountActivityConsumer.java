package dev.ledger.payments.activity;

import java.util.UUID;

import dev.ledger.payments.transfer.TransferCompleted;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Example downstream consumer: keeps per-account totals. The deduplication row and the totals
 * commit together, so an event delivered twice counts once.
 */
@Component
class AccountActivityConsumer {

    private static final String NAME = "account-activity";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    AccountActivityConsumer(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional
    @KafkaListener(topics = TransferCompleted.TOPIC)
    public void on(String payload) {
        TransferCompleted event = json.readValue(payload, TransferCompleted.class);
        int firstTime = jdbc.sql("INSERT INTO processed_events (consumer, event_id) VALUES (?, ?) ON CONFLICT DO NOTHING")
                .params(NAME, event.eventId()).update();
        if (firstTime == 0) {
            return;
        }
        // Same reason as in the ledger: a fixed order avoids deadlocks between partitions.
        if (event.fromAccount().toString().compareTo(event.toAccount().toString()) < 0) {
            sent(event);
            received(event);
        } else {
            received(event);
            sent(event);
        }
    }

    private void sent(TransferCompleted event) {
        add(event.fromAccount(), 0, 1, 0, event.amount());
    }

    private void received(TransferCompleted event) {
        add(event.toAccount(), 1, 0, event.amount(), 0);
    }

    private void add(UUID account, int in, int out, long received, long sent) {
        jdbc.sql("""
                INSERT INTO account_activity AS a
                    (account_id, transfers_in, transfers_out, total_received, total_sent)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (account_id) DO UPDATE SET
                    transfers_in   = a.transfers_in   + excluded.transfers_in,
                    transfers_out  = a.transfers_out  + excluded.transfers_out,
                    total_received = a.total_received + excluded.total_received,
                    total_sent     = a.total_sent     + excluded.total_sent""")
                .params(account, in, out, received, sent).update();
    }
}
