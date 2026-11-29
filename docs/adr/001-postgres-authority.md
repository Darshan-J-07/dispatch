# ADR 001 — PostgreSQL owns execution state

## Decision

Store job transitions, fences, history and the outbox in PostgreSQL. Row locks and constraints make admission and completion atomic across processes.

## Consequences

Redis can be rebuilt from queued state. Database availability controls submissions and progress.
