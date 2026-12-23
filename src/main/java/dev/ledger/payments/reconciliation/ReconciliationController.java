package dev.ledger.payments.reconciliation;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Recomputes the books from the entries and compares them with the stored balances, and checks
 * that the money parked in clearing is exactly what pending payouts have reserved.
 */
@RestController
public class ReconciliationController {

    public record Report(long entriesSum, long divergentAccounts, long unbalancedTransfers,
            long clearingDifference) {

        public boolean isConsistent() {
            return entriesSum == 0 && divergentAccounts == 0 && unbalancedTransfers == 0
                    && clearingDifference == 0;
        }
    }

    private final JdbcClient jdbc;

    ReconciliationController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/reconciliation")
    public Report reconcile() {
        // A single statement sees a single snapshot, so transfers in flight cannot skew the result.
        return jdbc.sql("""
                SELECT
                  (SELECT coalesce(sum(amount), 0)::bigint FROM ledger_entries) AS entries_sum,
                  (SELECT count(*) FROM accounts a
                     LEFT JOIN (SELECT account_id, sum(amount) AS total FROM ledger_entries GROUP BY account_id) e
                       ON e.account_id = a.id
                    WHERE a.balance <> coalesce(e.total, 0)) AS divergent_accounts,
                  (SELECT count(*) FROM transfers t
                     LEFT JOIN (SELECT transfer_id, sum(amount) AS total, count(*) AS n
                                  FROM ledger_entries GROUP BY transfer_id) e ON e.transfer_id = t.id
                    WHERE e.n IS DISTINCT FROM 2 OR e.total <> 0) AS unbalanced_transfers,
                  (SELECT coalesce(sum(abs(a.balance - coalesce(p.reserved, 0))), 0)::bigint FROM accounts a
                     LEFT JOIN (SELECT currency, sum(amount) AS reserved FROM payouts
                                 WHERE status = 'PENDING' GROUP BY currency) p ON p.currency = a.currency
                    WHERE a.system AND a.owner = 'payouts-clearing') AS clearing_difference""")
                .query(Report.class).single();
    }
}
