# ADR 005 — Use leased ownership and fencing

## Decision

Store an owner, deadline, lease and incrementing fence on each claim. Compare them under a PostgreSQL row lock for renewal and finalization.

## Consequences

Crash recovery is delayed by the lease. An interrupted worker can still be computing when a new fence becomes valid.
