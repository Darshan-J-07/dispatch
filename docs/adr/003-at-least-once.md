# ADR 003 — Deliver work at least once

## Decision

Retry ambiguous publishes and redrive queued PostgreSQL records. Reject duplicates with the current state and queued revision.

## Consequences

A worker may execute a handler again after a crash. External destinations must participate in deduplication to guarantee effects.
