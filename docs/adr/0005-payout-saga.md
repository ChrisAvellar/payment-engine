# 5. Pay external banks with an orchestrated saga

**Status:** accepted

## Context
A payout ends in a bank we do not control, so it cannot be part of our database transaction. The hard case is not a refusal but silence: after a timeout, the bank may or may not have paid.

## Decision
The payout is a state machine stored in Postgres, and each local step is one transaction:

| Step | Money moves | Status |
|---|---|---|
| Request | customer → clearing | `PENDING` |
| Bank says `PAID` | clearing → external cash | `COMPLETED` |
| Bank says `REFUSED` | clearing → customer (compensation) | `REFUNDED` |
| No clear answer | nothing | stays `PENDING`, asked again later |

- **Only an explicit refusal is compensated.** Refunding after a timeout would pay twice whenever the bank had in fact paid.
- The payout id is the bank's idempotency key, so asking again is safe.
- A worker claims payouts with `SKIP LOCKED` and a lease. No transaction is open during the HTTP call. If a worker dies, the lease expires and another continues.
- The final status is written with `WHERE status = 'PENDING'`, so of two late answers only the first moves money.

## Alternatives
- **Choreography through Kafka events:** no central coordinator, but the state of a payout would be spread over several consumers. With one remote step it adds parts without removing any.
- **A workflow engine (Temporal, Camunda):** worth it with many steps and long waits; heavy for this one.
- **Debiting only after the bank confirms:** the customer could spend the money while the bank is paying it.

## Consequences
- It depends on the bank honouring idempotency keys. For one that does not, the unclear case would need a status query or manual review.
- Retries never stop on their own. `payouts_oldest_pending_seconds` must have an alert, and a person decides what to do about a bank that never answers.
- Clearing is one row per currency that every payout locks, which limits throughput like any hot account (see ADR 2).
