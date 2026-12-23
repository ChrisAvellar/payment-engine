package dev.ledger.payments.transfer;

import java.util.UUID;

/** Published event. {@code eventId} lets consumers discard redeliveries. */
public record TransferCompleted(UUID eventId, UUID transferId, UUID fromAccount, UUID toAccount,
        long amount, String currency) {

    public static final String TOPIC = "transfers.completed";
}
