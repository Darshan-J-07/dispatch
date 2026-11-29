# ADR 002 — Redis Streams transports work

## Decision

Use one consumer group with pending entries and bounded stream retention. Carry a job ID and queued revision so transport messages stay small.

## Consequences

Claim and redrive still rely on PostgreSQL when Redis loses history. Workers reclaim old pending entries.
