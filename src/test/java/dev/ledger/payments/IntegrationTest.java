package dev.ledger.payments;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import dev.ledger.payments.account.AccountRepository;
import dev.ledger.payments.outbox.OutboxRepository;
import dev.ledger.payments.reconciliation.ReconciliationController;
import dev.ledger.payments.transfer.TransferService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** Real Postgres and Kafka, started once and shared by all subclasses. */
@SpringBootTest(properties = {
        // Failures injected on purpose would otherwise print thousands of stack traces.
        "logging.level.com.zaxxer.hikari=ERROR",
        "logging.level.org.apache.kafka=WARN",
        "logging.level.org.springframework.jdbc.support=OFF",
        "logging.level.org.springframework.transaction.interceptor=OFF" })
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
abstract class IntegrationTest {

    @Autowired
    AccountRepository accounts;
    @Autowired
    TransferService transfers;
    @Autowired
    OutboxRepository outbox;
    @Autowired
    ReconciliationController reconciliation;
    @Autowired
    JdbcClient jdbc;

    static String key() {
        return UUID.randomUUID().toString();
    }

    UUID accountWith(long balance) {
        UUID id = accounts.create("test", "BRL").id();
        if (balance > 0) {
            transfers.deposit(key(), id, balance);
        }
        return id;
    }

    long balance(UUID account) {
        return accounts.find(account).orElseThrow().balance();
    }

    long totalBalance(List<UUID> ids) {
        return ids.stream().mapToLong(this::balance).sum();
    }

    long transfersWithKeyPrefix(String prefix) {
        return jdbc.sql("SELECT count(*) FROM transfers WHERE idempotency_key LIKE ?")
                .param(prefix + "%").query(Long.class).single();
    }

    void assertBooksAreConsistent() {
        assertThat(reconciliation.reconcile()).matches(ReconciliationController.Report::isConsistent, "consistent");
    }

    /** Every published event was applied exactly once: the projection matches the ledger. */
    void awaitProjectionMatchesLedger() {
        await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(300)).untilAsserted(() -> {
            assertThat(outbox.countPending()).isZero();
            assertThat(jdbc.sql("""
                    SELECT count(*) FROM
                      (SELECT account_id, count(*) FILTER (WHERE amount > 0) AS n_in,
                              count(*) FILTER (WHERE amount < 0) AS n_out, sum(amount) AS net
                         FROM ledger_entries GROUP BY account_id) l
                      FULL JOIN account_activity a USING (account_id)
                    WHERE (l.n_in, l.n_out, l.net) IS DISTINCT FROM
                          (a.transfers_in, a.transfers_out, (a.total_received - a.total_sent)::numeric)""")
                    .query(Long.class).single()).isZero();
        });
    }

    /** Tasks still running after a minute are cancelled, which fails the test instead of hanging the build. */
    static <T> List<T> runConcurrently(int threads, List<Callable<T>> tasks) throws Exception {
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<T> results = new ArrayList<>();
            for (Future<T> future : pool.invokeAll(tasks, 60, TimeUnit.SECONDS)) {
                results.add(future.get());
            }
            return results;
        }
    }
}
