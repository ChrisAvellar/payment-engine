package dev.ledger.payments.outbox;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Publishes committed events to Kafka, at least once. A crash between the broker's
 * acknowledgement and the commit below republishes the batch, so consumers must deduplicate.
 */
@Component
class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final OutboxRepository outbox;
    private final KafkaTemplate<String, String> kafka;
    private final TransactionTemplate transaction;
    private final int batchSize;

    OutboxRelay(OutboxRepository outbox, KafkaTemplate<String, String> kafka, TransactionTemplate transaction,
            MeterRegistry metrics, @Value("${outbox.batch-size}") int batchSize) {
        this.outbox = outbox;
        this.kafka = kafka;
        this.transaction = transaction;
        this.batchSize = batchSize;
        Gauge.builder("outbox.pending", outbox, OutboxRepository::countPending)
                .description("Events committed but not yet published").register(metrics);
    }

    @Scheduled(fixedDelayString = "${outbox.poll-interval}")
    void drain() {
        boolean fullBatch;
        do {
            fullBatch = Boolean.TRUE.equals(transaction.execute(status -> publishBatch()));
        } while (fullBatch);
    }

    /** @return true when a whole batch went out, so there may be more waiting */
    private boolean publishBatch() {
        if (!outbox.tryLockRelay()) {
            return false;
        }
        Map<Long, CompletableFuture<?>> sent = new LinkedHashMap<>();
        for (OutboxRepository.Message message : outbox.nextPending(batchSize)) {
            try {
                sent.put(message.id(), kafka.send(message.topic(), message.messageKey(), message.payload()));
            } catch (RuntimeException e) {
                log.warn("Kafka unavailable, events stay in the outbox: {}", e.getMessage());
                break;
            }
        }
        List<Long> acknowledged = new ArrayList<>();
        Throwable failure = null;
        for (Map.Entry<Long, CompletableFuture<?>> entry : sent.entrySet()) {
            try {
                entry.getValue().join(); // bounded by delivery.timeout.ms
                acknowledged.add(entry.getKey());
            } catch (RuntimeException e) {
                failure = e;
            }
        }
        if (failure != null) {
            log.warn("{} of {} events not acknowledged, will retry: {}",
                    sent.size() - acknowledged.size(), sent.size(), failure.getMessage());
        }
        if (!acknowledged.isEmpty()) {
            outbox.markPublished(acknowledged);
        }
        return acknowledged.size() == batchSize;
    }
}
