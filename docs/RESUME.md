# Resume project entry

## Dispatch — Distributed Job Execution Engine

**Repository target** · [Darshan-J-07/dispatch](https://github.com/Darshan-J-07/dispatch)

**Verified stack** · Java 21, Spring Boot, Spring Security, PostgreSQL, Redis Streams, Flyway, React, TypeScript, JUnit, Playwright, Micrometer and Prometheus.

Use bullets that reflect the work you can independently demonstrate. Dispatch was developed with AI assistance. In interviews, describe your own changes, experiments and review. The bullets below characterize the project and its verification.

- Distributed execution engine with bounded Java workers, priority aging, delayed jobs, retries and dead-letter recovery.
- PostgreSQL transactions and a Redis Streams outbox support at-least-once delivery. Worker leases and fencing reject stale results after failover.
- DAG workflow orchestration uses topological validation, transactional dependency release and configurable failure propagation.
- Authenticated React console exposes real-time job history and worker capacity. JUnit and Playwright cover concurrent claims, workflow execution, failures and access controls.

## Verification

A local Windows environment ran Java 21, PostgreSQL 17.12, Redis 8.2.10 and multiple independent Java workers. The initial baseline passed 45 checks. The pre-release audit records the expanded suite and results. An eight-worker run completed 10,000 synthetic jobs in 152.40 seconds with zero failures. The recorded crash demonstration shows a lost first lease followed by a successful new fence on another worker. [Current audit and test results](../PRE_RELEASE_AUDIT.md) · [Raw benchmark workloads and observed results](../benchmarks/README.md)

The benchmark uses a bounded synthetic handler and a single development host. The current evidence comes from a local test deployment. Container builds and hosted CI execution require a Docker-capable runner.

## Jake's Resume LaTeX

```latex
\resumeProjectHeading
  {\textbf{Dispatch -- Distributed Job Execution Engine} $|$
  \emph{Java 21, Spring Boot, PostgreSQL, Redis, React}}{}
  \resumeItemListStart
    \resumeItem{Distributed job execution engine with bounded concurrent
      workers, priority aging, automatic retries, and dead-letter recovery.}
    \resumeItem{Transactional outbox, Redis Streams consumer groups,
      PostgreSQL leases, and fencing for at-least-once delivery and
      stale result rejection.}
    \resumeItem{DAG workflow orchestration with topological validation,
      transactional fan-in, and an authenticated real-time React console.}
    \resumeItem{Verified worker crash recovery with real PostgreSQL and Redis.
      Completed 10,000 synthetic jobs with eight workers on one host and zero failures.}
  \resumeItemListEnd
```

Add the repository hyperlink after publication. Use the project report to choose a benchmark result you can reproduce and explain.
