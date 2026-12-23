# 3. Idempotency key stored with the transfer

**Status:** accepted

## Context
When a connection drops, the client cannot know whether the transfer was committed. It must be able to ask again safely.

## Decision
`Idempotency-Key` is mandatory and is a unique column of `transfers`, claimed with `INSERT ... ON CONFLICT DO NOTHING` in the same transaction that moves the money. If two identical requests race, Postgres makes the second wait for the first.

- Same key, same request: the original transfer is returned with `200` and `Idempotency-Replayed: true`.
- Same key, different request: `422`.
- A rejected transfer (for example, insufficient funds) rolls back and frees its key, so it can be tried again.

## Alternatives
- **Key in Redis with a TTL:** faster to check, but it can disagree with the database after a crash, which is the exact case the key exists for.

## Consequences
- Keys live as long as the transfer. There is no expiry window in which a late retry could pay twice.
- Keys are global. With authentication in place they should be scoped per client.
