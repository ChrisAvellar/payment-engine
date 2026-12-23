package dev.ledger.payments.transfer;

import java.time.OffsetDateTime;
import java.util.UUID;

/** @param amount in minor units (cents) */
public record Transfer(UUID id, String idempotencyKey, UUID fromAccount, UUID toAccount,
        long amount, String currency, OffsetDateTime createdAt) {
}
