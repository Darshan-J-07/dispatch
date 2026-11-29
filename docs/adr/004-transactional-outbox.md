# ADR 004 — Commit admission and outbox together

## Decision

Write the queued transition and outbox marker in one transaction. Delivery publishes with locked outbox rows and then persists its acknowledgement.

## Consequences

A crash between publishing and marking published can produce duplicate transport records.
