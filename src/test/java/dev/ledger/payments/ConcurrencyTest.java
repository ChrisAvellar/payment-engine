package dev.ledger.payments;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;

import dev.ledger.payments.transfer.TransferRejectedException;
import dev.ledger.payments.transfer.TransferService;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ConcurrencyTest extends IntegrationTest {

    @Test
    void oneKeySentManyTimesAtOnceMovesMoneyOnce() throws Exception {
        UUID from = accountWith(1_000_00);
        UUID to = accountWith(0);
        String key = key();
        Callable<TransferService.Result> request = () -> transfers.transfer(key, from, to, 10_00, "BRL");

        List<TransferService.Result> results = runConcurrently(32, Collections.nCopies(100, request));

        assertThat(results).filteredOn(result -> !result.replayed()).hasSize(1);
        assertThat(results).extracting(result -> result.transfer().id()).containsOnly(results.getFirst().transfer().id());
        assertThat(balance(to)).isEqualTo(10_00);
    }

    @Test
    void cannotSpendTheSameMoneyTwice() throws Exception {
        UUID from = accountWith(100_00);
        UUID to = accountWith(0);
        Callable<Boolean> spendAll = () -> tryTransfer(key(), from, to, 100_00);

        assertThat(runConcurrently(32, Collections.nCopies(50, spendAll))).filteredOn(ok -> ok).hasSize(1);
        assertThat(balance(from)).isZero();
    }

    /** Few accounts, many threads, both directions: the worst case for deadlocks and lost updates. */
    @Test
    void moneyIsConservedUnderHeavyContention() throws Exception {
        List<UUID> ids = IntStream.range(0, 4).mapToObj(i -> accountWith(100_00)).toList();
        Random random = new Random(42);
        List<Callable<Boolean>> tasks = new ArrayList<>();
        for (int i = 0; i < 3_000; i++) {
            int from = random.nextInt(4);
            int to = (from + 1 + random.nextInt(3)) % 4;
            long amount = 1 + random.nextInt(60_00);
            tasks.add(() -> tryTransfer(key(), ids.get(from), ids.get(to), amount));
        }

        // Any deadlock or lock timeout would surface here as an exception.
        assertThat(runConcurrently(32, tasks)).contains(true, false);

        assertThat(totalBalance(ids)).isEqualTo(400_00);
        assertBooksAreConsistent();
    }

    private boolean tryTransfer(String key, UUID from, UUID to, long amount) {
        try {
            transfers.transfer(key, from, to, amount, "BRL");
            return true;
        } catch (TransferRejectedException e) {
            assertThat(e.reason()).isEqualTo(TransferRejectedException.Reason.INSUFFICIENT_FUNDS);
            return false;
        }
    }
}
