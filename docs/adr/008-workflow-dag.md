# ADR 008 — Model workflows as a validated DAG

## Decision

Represent dependencies as predecessor edges between named jobs and validate using Kahn's algorithm. Reconcile under workflow row locks.

## Consequences

Children become eligible after reconciliation. Require-success skips blocked children, while all-terminal allows cleanup-style jobs.
