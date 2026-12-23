package dev.ledger.payments;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import com.zaxxer.hikari.HikariDataSource;
import dev.ledger.payments.transfer.TransferCompleted;
import org.apache.kafka.clients.consumer.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.TransactionException;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

class FailureTest extends IntegrationTest {

    @Autowired
    KafkaContainer kafkaContainer;
    @Autowired
    KafkaTemplate<String, String> kafka;
    @Autowired
    ConsumerFactory<String, String> consumers;
    @Autowired
    JsonMapper json;
    @Autowired
    HikariDataSource pool;

    @Test
    void transfersKeepWorkingWhileKafkaIsDownAndNoEventIsLost() throws Exception {
        List<UUID> ids = List.of(accountWith(1_000_00), accountWith(0));
        awaitProjectionMatchesLedger();
        var docker = DockerClientFactory.instance().client();

        docker.pauseContainerCmd(kafkaContainer.getContainerId()).exec();
        try {
            for (int i = 0; i < 50; i++) {
                transfers.transfer(key(), ids.get(0), ids.get(1), 1_00, "BRL");
            }
            // Longer than delivery.timeout.ms, so the relay really fails and has to retry.
            Thread.sleep(7_000);
            assertThat(outbox.countPending()).isEqualTo(50);
        } finally {
            docker.unpauseContainerCmd(kafkaContainer.getContainerId()).exec();
        }

        awaitProjectionMatchesLedger();
        assertThat(balance(ids.get(1))).isEqualTo(50_00);
    }

    /**
     * Kills database connections during the load. A client that gets an error cannot know whether
     * the commit happened, so it repeats the request with the same key until it gets an answer.
     */
    @Test
    void killedDatabaseConnectionsNeitherLoseNorDuplicateTransfers() throws Exception {
        List<UUID> ids = IntStream.range(0, 10).mapToObj(i -> accountWith(1_000_00)).toList();
        String run = key();
        AtomicInteger clientErrors = new AtomicInteger();
        AtomicBoolean loadRunning = new AtomicBoolean(true);

        Thread chaos = Thread.ofPlatform().start(() -> {
            while (loadRunning.get()) {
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

        List<Callable<Void>> tasks = new ArrayList<>();
        for (int i = 0; i < 4_000; i++) {
            String key = run + "-" + i;
            UUID from = ids.get(i % 10);
            UUID to = ids.get((i + 1 + i % 7) % 10);
            tasks.add(() -> {
                transferUntilAnswered(key, from, to, clientErrors);
                return null;
            });
        }
        try {
            runConcurrently(16, tasks);
        } finally {
            loadRunning.set(false);
            chaos.join();
            pool.getHikariPoolMXBean().softEvictConnections(); // the assertions below need live connections
        }

        System.out.println("Requests that failed and were retried: " + clientErrors.get());
        assertThat(clientErrors.get()).as("the fault injection must actually hurt").isPositive();
        assertThat(transfersWithKeyPrefix(run)).isEqualTo(4_000);
        assertThat(totalBalance(ids)).isEqualTo(10_000_00);
        assertBooksAreConsistent();
        awaitProjectionMatchesLedger();
    }

    @Test
    void anEventDeliveredTwiceCountsOnce() throws Exception {
        UUID from = UUID.randomUUID();
        UUID to = UUID.randomUUID();
        String first = json.writeValueAsString(new TransferCompleted(UUID.randomUUID(), UUID.randomUUID(), from, to, 5_00, "BRL"));
        String last = json.writeValueAsString(new TransferCompleted(UUID.randomUUID(), UUID.randomUUID(), from, to, 7_00, "BRL"));
        try {
            // Same key, same partition: once "last" has been applied, both copies of "first" were seen.
            for (String payload : List.of(first, first, last)) {
                kafka.send(TransferCompleted.TOPIC, "same-key", payload).get();
            }
            await().atMost(Duration.ofSeconds(20)).until(() -> received(to) >= 12_00);
            assertThat(received(to)).isEqualTo(12_00);
        } finally {
            // These events have no ledger counterpart; remove them so other tests can compare totals.
            jdbc.sql("DELETE FROM account_activity WHERE account_id IN (?, ?)").params(from, to).update();
        }
    }

    @Test
    void aMalformedMessageGoesToTheDeadLetterTopicWithoutBlockingTheOthers() throws Exception {
        String poison = "not json " + key();
        kafka.send(TransferCompleted.TOPIC, "poison", poison).get();
        accountWith(10_00);

        try (Consumer<String, String> consumer = consumers.createConsumer("dlt-check-" + key(), "")) {
            consumer.subscribe(List.of(TransferCompleted.TOPIC + "-dlt"));
            List<String> deadLetters = new ArrayList<>();
            await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
                consumer.poll(Duration.ofMillis(200)).forEach(record -> deadLetters.add(record.value()));
                assertThat(deadLetters).contains(poison);
            });
        }
        awaitProjectionMatchesLedger();
    }

    private long received(UUID account) {
        return jdbc.sql("SELECT total_received FROM account_activity WHERE account_id = ?")
                .param(account).query(Long.class).optional().orElse(0L);
    }

    private void transferUntilAnswered(String key, UUID from, UUID to, AtomicInteger errors) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (true) {
            try {
                transfers.transfer(key, from, to, 1_00, "BRL");
                return;
            } catch (DataAccessException | TransactionException e) {
                errors.incrementAndGet();
                if (System.nanoTime() > deadline) {
                    throw e;
                }
                Thread.sleep(20);
            }
        }
    }
}
