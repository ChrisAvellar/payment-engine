# 4. One service, not several

**Status:** accepted

## Context
Accounts, transfers and entries must change together, always.

## Decision
They live in one service and one database. Kafka is the boundary: anything that can be eventually consistent (statements, notifications, analytics) consumes events and can become a separate service without touching the ledger.

## Consequences
- The central guarantee is a local transaction, not a distributed protocol.
- A saga becomes necessary only when a step leaves this database, such as an external bank payout. That is the next item on the roadmap.
