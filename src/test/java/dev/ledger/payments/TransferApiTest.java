package dev.ledger.payments;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import static org.assertj.core.api.Assertions.assertThat;

class TransferApiTest extends IntegrationTest {

    private static final UUID SYSTEM_BRL = UUID.fromString("00000000-0000-0000-0000-000000000986");

    @Autowired
    MockMvcTester mvc;

    @Test
    void movesMoneyBetweenAccounts() {
        UUID from = accountWith(100_00);
        UUID to = accountWith(0);

        assertThat(post(key(), from, to, 30_00, "BRL")).hasStatus(201);

        assertThat(balance(from)).isEqualTo(70_00);
        assertThat(balance(to)).isEqualTo(30_00);
        assertThat(mvc.get().uri("/accounts/{id}/entries", from)).hasStatusOk()
                .bodyJson().extractingPath("$[*].amount").asArray().containsExactly(-30_00, 100_00);
        assertThat(mvc.get().uri("/reconciliation")).hasStatusOk()
                .bodyJson().extractingPath("$.consistent").isEqualTo(true);
    }

    @Test
    void repeatingARequestReturnsTheOriginalEvenWhenFundsAreGone() {
        UUID from = accountWith(50_00);
        UUID to = accountWith(0);
        String key = key();

        assertThat(post(key, from, to, 50_00, "BRL")).hasStatus(201);
        assertThat(post(key, from, to, 50_00, "BRL")).hasStatus(200).hasHeader("Idempotency-Replayed", "true");

        assertThat(balance(from)).isZero();
        assertThat(balance(to)).isEqualTo(50_00);
    }

    @Test
    void sameKeyWithADifferentRequestIsRejected() {
        UUID from = accountWith(50_00);
        UUID to = accountWith(0);
        String key = key();
        post(key, from, to, 10_00, "BRL");

        assertRejected(post(key, from, to, 20_00, "BRL"), "IDEMPOTENCY_KEY_REUSED");
        assertThat(balance(to)).isEqualTo(10_00);
    }

    @Test
    void aRejectedTransferLeavesNoTraceAndItsKeyCanBeRetried() {
        UUID from = accountWith(10_00);
        UUID to = accountWith(0);
        String key = key();

        assertRejected(post(key, from, to, 10_01, "BRL"), "INSUFFICIENT_FUNDS");
        assertThat(transfersWithKeyPrefix(key)).isZero();

        transfers.deposit(key(), from, 1);
        assertThat(post(key, from, to, 10_01, "BRL")).hasStatus(201);
    }

    @Test
    void businessRulesAndValidation() {
        UUID brl = accountWith(10_00);
        UUID usd = accounts.create("test", "USD").id();

        assertRejected(post(key(), brl, usd, 1, "BRL"), "CURRENCY_MISMATCH");
        assertRejected(post(key(), brl, brl, 1, "BRL"), "SAME_ACCOUNT");
        assertRejected(post(key(), SYSTEM_BRL, brl, 1, "BRL"), "SYSTEM_ACCOUNT");
        assertThat(post(key(), brl, UUID.randomUUID(), 1, "BRL")).hasStatus(404);
        assertThat(post(key(), brl, usd, -5, "BRL")).hasStatus(400);
        assertThat(mvc.post().uri("/transfers").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .hasStatus(400);
    }

    private static void assertRejected(MvcTestResult result, String code) {
        assertThat(result).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo(code);
    }

    private MvcTestResult post(String key, UUID from, UUID to, long amount, String currency) {
        return mvc.post().uri("/transfers").header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"fromAccount":"%s","toAccount":"%s","amount":%d,"currency":"%s"}"""
                        .formatted(from, to, amount, currency))
                .exchange();
    }
}
