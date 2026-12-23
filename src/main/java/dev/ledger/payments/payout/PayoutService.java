package dev.ledger.payments.payout;

import java.util.Optional;
import java.util.UUID;

import dev.ledger.payments.account.Account;
import dev.ledger.payments.account.AccountNotFoundException;
import dev.ledger.payments.account.AccountRepository;
import dev.ledger.payments.account.SystemAccount;
import dev.ledger.payments.transfer.TransferRejectedException;
import dev.ledger.payments.transfer.TransferRejectedException.Reason;
import dev.ledger.payments.transfer.TransferService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The local steps of the payout saga. Each one is a single database transaction:
 * <pre>
 * request   customer -> clearing        PENDING
 * complete  clearing -> external cash   COMPLETED
 * refund    clearing -> customer        REFUNDED   (compensation)
 * </pre>
 * The remote step, calling the bank, happens between them in {@link PayoutWorker}.
 */
@Service
public class PayoutService {

    /** @param replayed true when the key had already been used and nothing was reserved this time */
    public record Result(Payout payout, boolean replayed) {
    }

    private final PayoutRepository payouts;
    private final AccountRepository accounts;
    private final TransferService transfers;

    PayoutService(PayoutRepository payouts, AccountRepository accounts, TransferService transfers) {
        this.payouts = payouts;
        this.accounts = accounts;
        this.transfers = transfers;
    }

    @Transactional
    public Result request(String key, UUID accountId, String destination, long amount) {
        Account account = accounts.find(accountId).orElseThrow(() -> new AccountNotFoundException(accountId));
        if (account.system()) {
            throw new TransferRejectedException(Reason.SYSTEM_ACCOUNT, "System accounts cannot request payouts");
        }
        Optional<Payout> created = payouts.insertIfNew(key, accountId, destination, amount, account.currency());
        if (created.isEmpty()) {
            return replay(key, accountId, destination, amount);
        }
        Payout payout = created.get();
        transfers.internal(step(payout, "reserve"), accountId, clearing(payout), amount, payout.currency());
        return new Result(payout, false);
    }

    @Transactional
    public void complete(Payout payout) {
        if (payouts.finish(payout.id(), Payout.Status.COMPLETED, null)) {
            UUID external = accounts.system(SystemAccount.EXTERNAL_CASH, payout.currency()).id();
            transfers.internal(step(payout, "complete"), clearing(payout), external, payout.amount(), payout.currency());
        }
    }

    /** Only for a payout the bank explicitly refused. Silence from the bank is not a refusal. */
    @Transactional
    public void refund(Payout payout, String reason) {
        if (payouts.finish(payout.id(), Payout.Status.REFUNDED, reason)) {
            transfers.internal(step(payout, "refund"), clearing(payout), payout.accountId(), payout.amount(), payout.currency());
        }
    }

    public Optional<Payout> find(UUID id) {
        return payouts.find(id);
    }

    private Result replay(String key, UUID accountId, String destination, long amount) {
        Payout original = payouts.getByKey(key);
        boolean sameRequest = original.accountId().equals(accountId)
                && original.destination().equals(destination) && original.amount() == amount;
        if (!sameRequest) {
            throw new TransferRejectedException(Reason.IDEMPOTENCY_KEY_REUSED,
                    "Idempotency-Key was already used with a different request");
        }
        return new Result(original, true);
    }

    private UUID clearing(Payout payout) {
        return accounts.system(SystemAccount.PAYOUTS_CLEARING, payout.currency()).id();
    }

    private static String step(Payout payout, String name) {
        return TransferService.INTERNAL_KEY_PREFIX + "payout:" + payout.id() + ":" + name;
    }
}
