package dev.ledger.payments.transfer;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import dev.ledger.payments.account.Account;
import dev.ledger.payments.account.AccountNotFoundException;
import dev.ledger.payments.account.AccountRepository;
import dev.ledger.payments.account.SystemAccount;
import dev.ledger.payments.outbox.OutboxRepository;
import dev.ledger.payments.transfer.TransferRejectedException.Reason;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Moves money. Balances, ledger entries, the idempotency key and the outgoing event are
 * written in one database transaction: either all of them exist or none does.
 */
@Service
public class TransferService {

    /** Reserved for the engine's own steps; the API refuses client keys that start with it. */
    public static final String INTERNAL_KEY_PREFIX = "internal:";

    /** @param replayed true when the key had already been used and nothing was moved this time */
    public record Result(Transfer transfer, boolean replayed) {
    }

    private final AccountRepository accounts;
    private final TransferRepository transfers;
    private final OutboxRepository outbox;

    TransferService(AccountRepository accounts, TransferRepository transfers, OutboxRepository outbox) {
        this.accounts = accounts;
        this.transfers = transfers;
        this.outbox = outbox;
    }

    @Transactional
    public Result transfer(String key, UUID from, UUID to, long amount, String currency) {
        return move(key, from, to, amount, currency, false);
    }

    /** A deposit is an ordinary transfer whose source is the system account of the currency. */
    @Transactional
    public Result deposit(String key, UUID to, long amount) {
        Account target = accounts.find(to).orElseThrow(() -> new AccountNotFoundException(to));
        Account external = accounts.system(SystemAccount.EXTERNAL_CASH, target.currency());
        if (target.system()) {
            throw new TransferRejectedException(Reason.SYSTEM_ACCOUNT, "System accounts cannot receive deposits");
        }
        return move(key, external.id(), to, amount, target.currency(), true);
    }

    /** A step of a larger operation, which may touch system accounts. Joins the caller's transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Result internal(String key, UUID from, UUID to, long amount, String currency) {
        return move(key, from, to, amount, currency, true);
    }

    Optional<Transfer> find(UUID id) {
        return transfers.find(id);
    }

    private Result move(String key, UUID from, UUID to, long amount, String currency, boolean systemAllowed) {
        if (from.equals(to)) {
            throw new TransferRejectedException(Reason.SAME_ACCOUNT, "Source and destination are the same account");
        }
        List<Account> locked = accounts.lockInOrder(from, to);
        Account source = pick(locked, from);
        Account target = pick(locked, to);

        Optional<Transfer> created = transfers.insertIfNew(key, from, to, amount, currency);
        if (created.isEmpty()) {
            return replay(key, from, to, amount, currency);
        }

        // Checked only after the key: a retry must get its original answer even if funds are gone by now.
        if (!systemAllowed && (source.system() || target.system())) {
            throw new TransferRejectedException(Reason.SYSTEM_ACCOUNT, "System accounts cannot be used in transfers");
        }
        if (!source.currency().equals(currency) || !target.currency().equals(currency)) {
            throw new TransferRejectedException(Reason.CURRENCY_MISMATCH, "Both accounts must be in " + currency);
        }
        if (!source.system() && source.balance() < amount) {
            throw new TransferRejectedException(Reason.INSUFFICIENT_FUNDS, "Insufficient funds");
        }

        Transfer transfer = created.get();
        post(transfer, source, -amount);
        post(transfer, target, amount);
        outbox.add(TransferCompleted.TOPIC, transfer.id().toString(),
                new TransferCompleted(UUID.randomUUID(), transfer.id(), from, to, amount, currency));
        return new Result(transfer, false);
    }

    private void post(Transfer transfer, Account account, long amount) {
        long balance = Math.addExact(account.balance(), amount);
        accounts.setBalance(account.id(), balance);
        transfers.addEntry(transfer.id(), account.id(), amount, balance);
    }

    private Result replay(String key, UUID from, UUID to, long amount, String currency) {
        Transfer original = transfers.getByKey(key);
        boolean sameRequest = original.fromAccount().equals(from) && original.toAccount().equals(to)
                && original.amount() == amount && original.currency().equals(currency);
        if (!sameRequest) {
            throw new TransferRejectedException(Reason.IDEMPOTENCY_KEY_REUSED,
                    "Idempotency-Key was already used with a different request");
        }
        return new Result(original, true);
    }

    private static Account pick(List<Account> locked, UUID id) {
        return locked.stream().filter(account -> account.id().equals(id)).findFirst()
                .orElseThrow(() -> new AccountNotFoundException(id));
    }
}
