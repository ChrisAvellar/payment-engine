package dev.ledger.payments.transfer;

/** The request is well formed but breaks a business rule. */
public class TransferRejectedException extends RuntimeException {

    public enum Reason {
        INSUFFICIENT_FUNDS, CURRENCY_MISMATCH, SAME_ACCOUNT, SYSTEM_ACCOUNT, IDEMPOTENCY_KEY_REUSED
    }

    private final Reason reason;

    public TransferRejectedException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
