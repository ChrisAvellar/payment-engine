# 2. Lock account rows in a fixed order

**Status:** accepted

## Context
Two transfers that read the same balance at the same time can both decide there are enough funds.

## Decision
Both account rows are locked with `SELECT ... ORDER BY id FOR NO KEY UPDATE` before anything else. The fixed order means A→B and B→A queue up instead of deadlocking. `NO KEY` is enough because the key never changes, and it does not block foreign-key checks from other tables.

## Alternatives
- **Optimistic locking (version column):** good when conflicts are rare. Popular accounts would cause many retries, each repeating the whole transaction.
- **SERIALIZABLE isolation:** correct, but also requires retries and is harder to reason about under load.
- **Deriving the balance from entries on every read:** no stored balance to protect, but reads get slower as history grows.

## Consequences
- Transfers touching the same account run one at a time. A very hot account limits throughput; the usual remedy is splitting it into sub-accounts.
- The system account of each currency is such a hot row, so deposits in one currency are serialized.
