package dev.ledger.payments;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Even a buggy application or a manual script cannot corrupt the books silently. */
class DatabaseGuardsTest extends IntegrationTest {

    @Autowired
    TransactionTemplate transaction;

    @Test
    void refusesToCommitAnUnbalancedTransfer() {
        UUID from = accountWith(10_00);
        UUID to = accountWith(0);
        UUID transfer = UUID.randomUUID();

        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            jdbc.sql("""
                    INSERT INTO transfers (id, idempotency_key, from_account, to_account, amount, currency)
                    VALUES (?, ?, ?, ?, 100, 'BRL')""").params(transfer, key(), from, to).update();
            jdbc.sql("INSERT INTO ledger_entries (transfer_id, account_id, amount, balance_after) VALUES (?, ?, 100, 100)")
                    .params(transfer, to).update();
        })).hasStackTraceContaining("is not balanced");
    }

    @Test
    void refusesToRewriteHistory() {
        UUID account = accountWith(10_00);

        assertThatThrownBy(() -> jdbc.sql("UPDATE ledger_entries SET amount = 1 WHERE account_id = ?")
                .param(account).update()).hasStackTraceContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM ledger_entries WHERE account_id = ?")
                .param(account).update()).hasStackTraceContaining("append-only");
    }

    @Test
    void refusesANegativeBalance() {
        UUID account = accountWith(10_00);

        assertThatThrownBy(() -> accounts.setBalance(account, -1)).hasStackTraceContaining("balance_not_negative");
    }
}
