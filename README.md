# Payment Engine

A double-entry ledger that moves money between accounts and stays correct when things break: duplicate requests, concurrent spending, dropped database connections, Kafka outages, banks that never answer.

**Java 21 · Spring Boot 4 · PostgreSQL · Kafka · Testcontainers · k6**

## Guarantees, and the test that proves each

| Guarantee | How | Test |
|---|---|---|
| A retried request never pays twice | Unique idempotency key claimed in the same transaction | `oneKeySentManyTimesAtOnceMovesMoneyOnce` |
| The same money is never spent twice | Row locks taken in a fixed order | `cannotSpendTheSameMoneyTwice` |
| No deadlocks between opposite transfers | Same | `moneyIsConservedUnderHeavyContention` |
| Dropped connections neither lose nor duplicate transfers | One transaction, plus retry with the same key | `killedDatabaseConnectionsNeitherLoseNorDuplicateTransfers` |
| Transfers work while Kafka is down, and no event is lost | Transactional outbox | `transfersKeepWorkingWhileKafkaIsDownAndNoEventIsLost` |
| An event delivered twice counts once | Deduplication row committed with the effect | `anEventDeliveredTwiceCountsOnce` |
| A malformed message does not block the queue | Dead letter topic | `aMalformedMessageGoesToTheDeadLetterTopicWithoutBlockingTheOthers` |
| A payout is never paid twice nor lost, even if the bank's reply is | Saga that compensates only an explicit refusal | `aLostReplyIsAskedAgainInsteadOfRefunded` |
| Ledger and bank agree on every payout after database failures | State machine with leases and idempotent steps | `ledgerAndBankAgreeEvenWhenDatabaseConnectionsAreKilled` |
| Books always balance and history is never edited | Database triggers and constraints | `DatabaseGuardsTest` |

Tests run against real Postgres and Kafka containers, with no mocks. The bank is a [small simulator](bank-simulator/bank.py) that can refuse, fail, or pay and drop the reply.

## Architecture

```mermaid
flowchart LR
    Client -->|POST /transfers<br/>Idempotency-Key| API
    subgraph tx [One database transaction]
        direction TB
        B[Balances] ~~~ L[Ledger entries] ~~~ K[Idempotency key] ~~~ O[Outbox]
    end
    API --> tx
    O --> Relay -->|at least once| Kafka[(Kafka)]
    Kafka --> Consumer[Activity consumer<br/>deduplicates]
    Kafka -.->|after retries| DLT[(Dead letters)]
```

### Paying an external bank

```mermaid
stateDiagram-v2
    [*] --> PENDING: funds moved to clearing
    PENDING --> COMPLETED: bank says PAID
    PENDING --> REFUNDED: bank says REFUSED,<br/>funds returned
    PENDING --> PENDING: timeout or error,<br/>ask again with the same id
```

A timeout is not a refusal: the bank may have paid. The engine keeps the money reserved and asks again instead of guessing.

## Run it

Only Docker is needed.

```bash
docker compose up --build
```

```bash
# Open two accounts
curl -X POST localhost:8080/accounts -H 'Content-Type: application/json' -d '{"owner":"ana","currency":"BRL"}'
curl -X POST localhost:8080/accounts -H 'Content-Type: application/json' -d '{"owner":"bia","currency":"BRL"}'

# Set ANA and BIA to the ids returned above.
# Deposit R$ 100.00, then transfer R$ 30.00 (amounts are in cents)
curl -X POST localhost:8080/accounts/$ANA/deposits -H 'Idempotency-Key: dep-1' \
     -H 'Content-Type: application/json' -d '{"amount":10000}'
curl -X POST localhost:8080/transfers -H 'Idempotency-Key: tr-1' -H 'Content-Type: application/json' \
     -d "{\"fromAccount\":\"$ANA\",\"toAccount\":\"$BIA\",\"amount\":3000,\"currency\":\"BRL\"}"

# Statement, and a full audit of the books
curl localhost:8080/accounts/$ANA/entries
curl localhost:8080/reconciliation
```

Run the transfer again: it returns the original with `Idempotency-Replayed: true` and moves nothing.

Try a payout. The destination decides how the simulated bank behaves: `refused-x`, `lost-reply-x`, `unstable-x`, or anything else to be paid.

```bash
curl -i -X POST localhost:8080/payouts -H 'Idempotency-Key: po-1' -H 'Content-Type: application/json' \
     -d "{\"accountId\":\"$ANA\",\"destination\":\"lost-reply-pix\",\"amount\":2000}"
curl localhost:8080/payouts/$PAYOUT   # PENDING, then COMPLETED with attempts: 2
```

Tests (JDK 21 and Docker): `./mvnw verify`. Metrics: `/actuator/prometheus`; alert on `outbox_pending` and `payouts_oldest_pending_seconds`.

## Load test

`docker compose run --rm k6` runs random transfers among 200 accounts with 32 virtual users for 30 seconds, then audits the books.

| Transfers | Throughput | Median | p95 | p99 | Errors | Books |
|---|---|---|---|---|---|---|
| 52,339 | ~1,500/s | 13 ms | 52 ms | 88 ms | 0 | consistent |

A single run, before payouts were added, with the application, Postgres, Kafka and k6 sharing one development machine (Docker Desktop, 16 CPUs, 8 GB). Read it as an order of magnitude, not a capacity figure.

## Design decisions

1. [Transactional outbox instead of dual writes or 2PC](docs/adr/0001-transactional-outbox.md)
2. [Pessimistic locks in a fixed order](docs/adr/0002-pessimistic-locking.md)
3. [Idempotency key stored with the transfer](docs/adr/0003-idempotency.md)
4. [One service, not several](docs/adr/0004-single-service.md)
5. [Orchestrated saga for external payouts](docs/adr/0005-payout-saga.md)

## Known limits

- No authentication or authorization: anyone can deposit, transfer or read `/reconciliation`.
- Reconciliation scans the whole ledger. Production would check incrementally against periodic snapshots.
- `outbox` and `processed_events` grow without cleanup.
- Payouts rely on the bank honouring idempotency keys, and one that never answers needs a person.
- Local Kafka is a single broker without replication, so it says nothing about losing a broker.

## Roadmap

- [ ] OAuth2, with idempotency keys scoped per client
- [ ] Distributed tracing across the outbox and Kafka
- [ ] Outbox cleanup job
