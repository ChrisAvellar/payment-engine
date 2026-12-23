package dev.ledger.payments.payout;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * @param amount in minor units (cents)
 * @param reason why the bank refused it, when refunded
 */
public record Payout(UUID id, UUID accountId, String destination, long amount, String currency,
        Status status, String reason, int attempts, OffsetDateTime createdAt, OffsetDateTime finishedAt) {

    public enum Status {
        /** Funds reserved; the bank has not given a final answer yet. */
        PENDING,
        COMPLETED,
        REFUNDED
    }
}
