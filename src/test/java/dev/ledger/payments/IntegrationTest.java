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
import java.util.concurrent.atomic.AtomicBoolean;

import com.zaxxer.hikari.HikariDataSource;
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
        "bank.read-timeout=2s",
        "payouts.poll-interval=100ms",
        "payouts.lease=5s",
        "payouts.max-retry-delay=2s",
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
    @Autowired
    HikariDataSource pool;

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

    interface Work {
        void run() throws Exception;
    }

    /** Runs the work while every connection of the application is killed again and again. */
    void whileKillingDatabaseConnections(Work work) throws Exception {
        AtomicBoolean running = new AtomicBoolean(true);
        Thread chaos = Thread.ofPlatform().start(() -> {
            while (running.get()) {
                try {
                    TimeUnit.MILLISECONDS.sleep(150);
                    jdbc.sql("""
                            SELECT count(pg_terminate_backend(pid)) FROM pg_stat_activity
                            WHERE datname = current_database() AND pid <> pg_backend_pid()""")
                            .query(Long.class).single();
                } catch (InterruptedException e) {
                    return;
                } catch (RuntimeException e) {
                    // The pool handed over a connection that this very thread had killed.
                }
            }
        });
        try {
            work.run();
        } finally {
            running.set(false);
            chaos.join();
            pool.getHikariPoolMXBean().softEvictConnections(); // assertions need live connections
        }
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
