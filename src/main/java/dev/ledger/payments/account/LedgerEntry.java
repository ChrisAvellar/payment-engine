package dev.ledger.payments.account;

import java.time.OffsetDateTime;
import java.util.UUID;

/** @param amount negative for a debit, positive for a credit */
public record LedgerEntry(long id, UUID transferId, long amount, long balanceAfter, OffsetDateTime createdAt) {
}
