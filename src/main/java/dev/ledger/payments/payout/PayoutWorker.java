package dev.ledger.payments.payout;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Drives pending payouts to a final state. All progress lives in the database, so a crash at
 * any point only means that another worker repeats the call to the bank with the same id.
 */
@Component
class PayoutWorker {

    private static final Logger log = LoggerFactory.getLogger(PayoutWorker.class);
    private static final int BATCH = 10;

    private final PayoutRepository payouts;
    private final PayoutService service;
    private final BankClient bank;
    private final Duration lease;
    private final Duration maxDelay;

    PayoutWorker(PayoutRepository payouts, PayoutService service, BankClient bank, MeterRegistry metrics,
            @Value("${payouts.lease}") Duration lease, @Value("${payouts.max-retry-delay}") Duration maxDelay) {
        this.payouts = payouts;
        this.service = service;
        this.bank = bank;
        this.lease = lease;
        this.maxDelay = maxDelay;
        Gauge.builder("payouts.oldest.pending", payouts, PayoutRepository::oldestPendingSeconds)
                .baseUnit("seconds").description("Age of the oldest payout without a final answer").register(metrics);
    }

    @Scheduled(fixedDelayString = "${payouts.poll-interval}")
    void run() {
        List<Payout> claimed;
        do {
            claimed = payouts.claimDue(BATCH, lease);
            try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
                claimed.forEach(payout -> threads.submit(() -> process(payout)));
            }
        } while (claimed.size() == BATCH);
    }

    private void process(Payout payout) {
        try {
            // No transaction is open here: a slow bank must not hold locks or connections.
            switch (bank.pay(payout)) {
                case BankClient.Answer.Paid paid -> service.complete(payout);
                case BankClient.Answer.Refused refused -> service.refund(payout, refused.reason());
                case BankClient.Answer.Unknown unknown -> {
                    Duration delay = backoff(payout.attempts());
                    log.warn("Payout {} without a final answer ({}), attempt {}, next in {}",
                            payout.id(), unknown.cause(), payout.attempts(), delay);
                    payouts.retryIn(payout.id(), delay);
                }
            }
        } catch (RuntimeException e) {
            log.warn("Payout {} could not be updated, will be retried when its lease ends: {}",
                    payout.id(), e.getMessage());
        }
    }

    /** 1s, 2s, 4s... up to the maximum. It never gives up: giving up would mean guessing. */
    private Duration backoff(int attempts) {
        Duration delay = Duration.ofSeconds(1L << Math.min(attempts - 1, 20));
        return delay.compareTo(maxDelay) < 0 ? delay : maxDelay;
    }
}
