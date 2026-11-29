# ADR 007 — Use capped exponential backoff with equal jitter

## Decision

Compute a base delay that doubles per try and choose uniformly between half the capped delay and its cap. Exhausted retryable jobs become dead letters.

## Consequences

The minimum half-delay avoids immediate hot loops. Manual requeue establishes a new budget while preserving monotonic history and fencing.
