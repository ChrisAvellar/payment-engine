package dev.ledger.payments;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;

import dev.ledger.payments.payout.Payout;
import dev.ledger.payments.payout.Payout.Status;
import dev.ledger.payments.payout.PayoutService;
import dev.ledger.payments.transfer.TransferRejectedException;
import dev.ledger.payments.transfer.TransferRejectedException.Reason;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.TransactionException;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

class PayoutTest extends IntegrationTest {

    @Autowired
    PayoutService payouts;
    @Autowired
    MockMvcTester mvc;
    @Value("${bank.url}")
    String bankUrl;

    @Test
    void aPaidPayoutLeavesTheLedger() {
        UUID account = accountWith(100_00);

        var response = mvc.post().uri("/payouts").header("Idempotency-Key", key())
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"accountId":"%s","destination":"pix-ana","amount":4000}""".formatted(account)).exchange();
        assertThat(response).hasStatus(202).bodyJson().extractingPath("$.status").isEqualTo("PENDING");
        assertThat(balance(account)).as("reserved at once").isEqualTo(60_00);

        String location = response.getResponse().getHeader("Location");
        await().untilAsserted(() -> assertThat(mvc.get().uri(location)).hasStatusOk()
                .bodyJson().extractingPath("$.status").isEqualTo("COMPLETED"));
        assertThat(balance(account)).isEqualTo(60_00);
        assertBooksAreConsistent();
    }

    @Test
    void aRefusedPayoutIsRefunded() {
        UUID account = accountWith(100_00);

        Payout payout = awaitFinal(request(account, "refused-by-bank", 40_00));

        assertThat(payout.status()).isEqualTo(Status.REFUNDED);
        assertThat(payout.reason()).isEqualTo("account closed");
        assertThat(balance(account)).isEqualTo(100_00);
        assertThat(executedByBank()).doesNotContainKey(payout.id().toString());
        assertBooksAreConsistent();
    }

    /** The dangerous case: the bank paid, but the answer never arrived. Refunding here would pay twice. */
    @Test
    void aLostReplyIsAskedAgainInsteadOfRefunded() {
        UUID account = accountWith(100_00);

        Payout payout = awaitFinal(request(account, "lost-reply-pix", 40_00));

        assertThat(payout.status()).isEqualTo(Status.COMPLETED);
        assertThat(payout.attempts()).isGreaterThan(1);
        assertThat(executedByBank()).containsEntry(payout.id().toString(), 1);
        assertThat(balance(account)).isEqualTo(60_00);
    }

    @Test
    void anUnstableBankIsRetriedUntilItAnswers() {
        UUID account = accountWith(100_00);

        Payout payout = awaitFinal(request(account, "unstable-bank", 40_00));

        assertThat(payout.status()).isEqualTo(Status.COMPLETED);
        assertThat(payout.attempts()).isGreaterThan(2);
    }

    @Test
    void oneKeySentManyTimesAtOnceReservesOnce() throws Exception {
        UUID account = accountWith(100_00);
        String key = key();
        Callable<PayoutService.Result> request = () -> payouts.request(key, account, "pix-ana", 10_00);

        List<PayoutService.Result> results = runConcurrently(16, Collections.nCopies(50, request));

        assertThat(results).filteredOn(result -> !result.replayed()).hasSize(1);
        assertThat(balance(account)).isEqualTo(90_00);
        assertThatThrownBy(() -> payouts.request(key, account, "pix-bia", 10_00))
                .isInstanceOfSatisfying(TransferRejectedException.class,
                        e -> assertThat(e.reason()).isEqualTo(Reason.IDEMPOTENCY_KEY_REUSED));
    }

    @Test
    void withoutFundsNothingIsReservedOrSent() {
        UUID account = accountWith(10_00);

        assertThatThrownBy(() -> request(account, "pix-ana", 10_01))
                .isInstanceOfSatisfying(TransferRejectedException.class,
                        e -> assertThat(e.reason()).isEqualTo(Reason.INSUFFICIENT_FUNDS));

        assertThat(balance(account)).isEqualTo(10_00);
        assertThat(jdbc.sql("SELECT count(*) FROM payouts WHERE account_id = ?").param(account)
                .query(Long.class).single()).isZero();
    }

    /** Two workers may hold the same payout if a lease expires. Only the first answer may move money. */
    @Test
    void aFinishedPayoutNeverChanges() {
        UUID account = accountWith(100_00);
        Payout payout = awaitFinal(request(account, "pix-ana", 40_00));

        payouts.refund(payout, "late answer");
        payouts.complete(payout);

        assertThat(payouts.find(payout.id()).orElseThrow().status()).isEqualTo(Status.COMPLETED);
        assertThat(balance(account)).isEqualTo(60_00);
        assertBooksAreConsistent();
    }

    /** A client could otherwise guess the key of a future step and block it. */
    @Test
    void clientsCannotUseTheKeysOfInternalSteps() {
        UUID account = accountWith(0);

        assertThat(mvc.post().uri("/accounts/{id}/deposits", account).header("Idempotency-Key", "internal:payout:x")
                .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":1}")).hasStatus(400);
    }

    @Test
    void ledgerAndBankAgreeEvenWhenDatabaseConnectionsAreKilled() throws Exception {
        String[] destinations = {"pix-ok", "refused-pix", "lost-reply-pix", "unstable-pix"};
        int count = 200;
        UUID account = accountWith(count * 1_00);
        String run = key();
        List<Callable<UUID>> tasks = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String key = run + "-" + i;
            String destination = destinations[i % destinations.length];
            tasks.add(() -> requestUntilAnswered(key, account, destination));
        }

        List<UUID> ids = new ArrayList<>();
        whileKillingDatabaseConnections(() -> {
            ids.addAll(runConcurrently(8, tasks));
            Thread.sleep(5_000); // the workers suffer too
        });

        await().atMost(Duration.ofSeconds(60)).until(() -> jdbc
                .sql("SELECT count(*) FROM payouts WHERE status = 'PENDING'").query(Long.class).single() == 0);
        Map<String, Integer> executed = executedByBank();
        for (UUID id : ids) {
            boolean completed = payouts.find(id).orElseThrow().status() == Status.COMPLETED;
            assertThat(executed.getOrDefault(id.toString(), 0)).as("payments made for " + id).isEqualTo(completed ? 1 : 0);
        }
        assertThat(ids).doesNotHaveDuplicates().hasSize(count);
        assertThat(balance(account)).as("only the refused quarter came back").isEqualTo(count / 4 * 1_00);
        assertBooksAreConsistent();
    }

    private Payout request(UUID account, String destination, long amount) {
        return payouts.request(key(), account, destination, amount).payout();
    }

    private Payout awaitFinal(Payout payout) {
        return await().atMost(Duration.ofSeconds(30)).until(() -> payouts.find(payout.id()).orElseThrow(),
                current -> current.status() != Status.PENDING);
    }

    private UUID requestUntilAnswered(String key, UUID account, String destination) throws InterruptedException {
        while (true) { // runConcurrently limits the total time
            try {
                return payouts.request(key, account, destination, 1_00).payout().id();
            } catch (DataAccessException | TransactionException e) {
                Thread.sleep(20);
            }
        }
    }

    private Map<String, Integer> executedByBank() {
        return RestClient.create(bankUrl).get().uri("/executed").retrieve()
                .body(new ParameterizedTypeReference<>() {
                });
    }
}
