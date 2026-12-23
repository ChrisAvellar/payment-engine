package dev.ledger.payments.account;

import java.util.UUID;

/** @param balance in minor units (cents) */
public record Account(UUID id, String owner, String currency, long balance, boolean system) {
}
