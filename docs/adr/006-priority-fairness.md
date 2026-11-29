# ADR 006 — Schedule with time-adjusted priority

## Decision

Merge bounded oldest candidates from five priority classes. Offset eligibility by 30 seconds per class and serialize global admission capacity with a transaction advisory lock.

## Consequences

The admission batch is ordered. Worker start and completion order depend on distributed availability.
