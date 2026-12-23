package dev.ledger.payments.account;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class AccountRepository {

    private static final String COLUMNS = "id, owner, currency, balance, system";

    private final JdbcClient jdbc;

    AccountRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Account create(String owner, String currency) {
        return jdbc.sql("INSERT INTO accounts (id, owner, currency) VALUES (?, ?, ?) RETURNING " + COLUMNS)
                .params(UUID.randomUUID(), owner, currency)
                .query(Account.class).single();
    }

    public Optional<Account> find(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM accounts WHERE id = ?")
                .param(id).query(Account.class).optional();
    }

    public Account system(SystemAccount role, String currency) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM accounts WHERE system AND owner = ? AND currency = ?")
                .params(role.owner, currency).query(Account.class).single();
    }

    /**
     * Locks both rows, always in id order, so that A->B and B->A running together
     * queue up instead of deadlocking. Must run inside a transaction.
     */
    public List<Account> lockInOrder(UUID a, UUID b) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM accounts WHERE id IN (?, ?) ORDER BY id FOR NO KEY UPDATE")
                .params(a, b).query(Account.class).list();
    }

    public void setBalance(UUID id, long balance) {
        jdbc.sql("UPDATE accounts SET balance = ? WHERE id = ?").params(balance, id).update();
    }

    public List<LedgerEntry> entries(UUID id, long before, int limit) {
        return jdbc.sql("""
                SELECT id, transfer_id, amount, balance_after, created_at FROM ledger_entries
                WHERE account_id = ? AND id < ? ORDER BY id DESC LIMIT ?""")
                .params(id, before, limit).query(LedgerEntry.class).list();
    }
}
