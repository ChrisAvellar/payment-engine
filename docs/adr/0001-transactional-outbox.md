# 1. Publish events through a transactional outbox

**Status:** accepted

## Context
A transfer has to change Postgres and tell other systems through Kafka. Writing to both directly leaves a gap: a crash between the two either loses the event or announces a transfer that was rolled back.

## Decision
The event is inserted into an `outbox` table in the same transaction as the transfer. A relay polls the table, publishes, and marks rows only after the broker acknowledges them. An advisory lock keeps a single relay active across instances.

## Alternatives
- **Two-phase commit (XA):** Kafka does not take part in XA transactions, and a stuck coordinator would hold locks on accounts.
- **Change data capture (Debezium):** lower latency and no polling, but one more distributed component to operate. The table layout would allow moving to it later.

## Consequences
- Transfers keep working while Kafka is down; events wait in the table.
- Delivery is at least once. Consumers must deduplicate by `eventId` (see `AccountActivityConsumer`).
- The relay holds a database connection while it waits for Kafka, limited by `delivery.timeout.ms`.
- Events of one account are not guaranteed to arrive in order. Consumers that need order must use `ledger_entries.id`.
- Published rows accumulate. Production would need a cleanup job or partitioning.
