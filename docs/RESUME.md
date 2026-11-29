# Resume project entry

## Dispatch — Distributed Job Execution Engine

**Public repository** · [Darshan-J-07/dispatch](https://github.com/Darshan-J-07/dispatch)

**Verified stack** · Java 21, Spring Boot, Spring Security, PostgreSQL, Redis Streams, Flyway, React, TypeScript, JUnit, Playwright, Micrometer and Prometheus.

Use bullets that reflect the work you can independently demonstrate. Dispatch was developed with AI assistance. In interviews, describe your own changes, experiments and review. The bullets below characterize the project and its verification.

- Distributed execution engine with bounded Java workers, priority aging, delayed jobs, retries and dead-letter recovery.
- PostgreSQL transactions and a Redis Streams outbox support at-least-once delivery. Worker leases and fencing reject stale results after failover.
- DAG workflow orchestration uses topological validation, transactional dependency release and configurable failure propagation.
- Authenticated React console exposes real-time job history and worker capacity. JUnit and Playwright cover concurrent claims, workflow execution, failures and access controls.

## Verification

A local Windows environment ran Java 21, PostgreSQL 17.12, Redis 8.2.10 and multiple independent Java workers. The [release readiness record](RELEASE_READINESS.md) documents the Spring upgrade regressions. An eight-worker run completed 10,000 synthetic jobs in 152.40 seconds with zero failures. The recorded crash demonstration shows a lost first lease followed by a successful new fence on another worker. [Pre-release audit](../PRE_RELEASE_AUDIT.md) · [Raw benchmark workloads and observed results](../benchmarks/README.md)

The benchmark uses a bounded synthetic handler and a single development host. The benchmark was run locally. GitHub Actions separately verified the backend, frontend and Docker Compose browser suite. The release suite comprises 58 automated tests, including 26 Java unit tests, 20 integration tests, 4 frontend unit tests and 8 browser tests. [Hosted verification](https://github.com/Darshan-J-07/dispatch/actions/workflows/verify.yml)

## Jake's Resume LaTeX

```latex
\resumeProjectHeading
  {\textbf{Dispatch -- Distributed Job Execution Engine} $|$
  \emph{Java 21, Spring Boot, PostgreSQL, Redis Streams, React, TypeScript}}
  {\href{https://github.com/Darshan-J-07/dispatch}{\underline{GitHub}}}
  \resumeItemListStart
    \resumeItem{Developed a distributed job execution engine in Java 21 and Spring Boot with
      bounded concurrent workers, priority scheduling, retries, and dead-letter recovery.}
    \resumeItem{Implemented at-least-once delivery with a PostgreSQL transactional outbox and Redis Streams,
      using worker leases and fencing to reject stale results after failover.}
    \resumeItem{Built DAG workflow orchestration with transactional fan-in and a live React/TypeScript console.
      Verified execution, recovery, and access controls across 58 automated tests.}
    \resumeItem{Benchmarked 10,000 synthetic jobs at 65.62 jobs per second with eight workers on one host
      and zero job failures, and verified recovery after a worker crash.}
  \resumeItemListEnd
```

Use the project report to choose a benchmark result you can reproduce and explain.
