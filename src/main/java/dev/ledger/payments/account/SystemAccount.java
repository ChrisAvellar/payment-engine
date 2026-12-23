package dev.ledger.payments.account;

/** Accounts created by migrations, one per currency. */
public enum SystemAccount {

    /** The world outside the ledger. Its negative balance is the money customers hold. */
    EXTERNAL_CASH("external-cash"),
    /** Money reserved for payouts the bank has not confirmed yet. */
    PAYOUTS_CLEARING("payouts-clearing");

    final String owner;

    SystemAccount(String owner) {
        this.owner = owner;
    }
}
