# Dispatch project report

This report records the initial implementation and measurement baseline. The [pre-release audit](PRE_RELEASE_AUDIT.md) records subsequent fixes and independent verification. The [release readiness record](docs/RELEASE_READINESS.md) covers the Spring upgrade and current verification.

## 1. Executive summary

Dispatch is a runnable distributed job execution system with PostgreSQL state, Redis Streams, independent Java worker processes and an authenticated React console. The verification uses real local services and recorded workload results.

## 2. Implemented architecture

A single Java artifact runs API, scheduler, delivery, worker and recovery roles through Spring profiles. PostgreSQL stores jobs, attempts, workflows, schedules and the outbox. Redis Streams transports job revisions, and the frontend accesses the versioned REST and SSE endpoints. [Architecture and sequence diagrams](docs/architecture/ENGINE.md)

## 3. Completed functionality

The engine supports immediate and delayed jobs, UTC recurring schedules, fair priority admission, retries, dead letters, cancellation, hard deadlines and expiration. It validates and executes fan-out and fan-in workflows. Ten registered handlers cover transforms, CSV, word frequencies, checksums, images, reports, primes, aggregation, approved HTTPS GET, and controlled demonstration failures.

## 4. Technology stack

Java 21, Spring Boot 4.1.3, Spring Framework 7.0.11, Spring Security, Spring Data JPA and Redis, JDBC, Flyway, Maven, PostgreSQL 17.12, Redis 8.2.10, React 19, TypeScript, Vite, Tailwind CSS, TanStack Query, Recharts, Actuator, Micrometer, Prometheus 3.8.1, Grafana 13.3.2, JUnit 5, Mockito, Testcontainers, Vitest, React Testing Library and Playwright.

## 5. Engineering decisions

PostgreSQL owns the state timeline. The outbox is committed with admission. Redis carries only a job ID and revision. Each attempt gets an incrementing fence and finite lease. Workflow input is static and recurrence coalesces missed ticks. [Architecture decision records](docs/adr/)

## 6. Algorithms and database access

Kahn's algorithm validates the graph in O(V + E). Per-priority partial index scans feed a bounded, time-adjusted rank order. A queue-sized capacity count and worker heartbeats bound admission. The workflow list fetches page counts in one grouped query. On 16,668 job rows, PostgreSQL selected the due, creation-order and pending-outbox indexes. The broad benchmark-name prefix used the creation-order index and filtered 10 recent nonmatching rows. Workflow page counts use one grouped query. [Observed PostgreSQL plans](docs/verification/query-plans.txt)

## 7. Concurrency implementation

PostgreSQL advisory locking guards the shared capacity estimate and row locks arbitrate individual transitions. Worker permits and bounded executor queues cap in-process concurrency. Reconciliation locks each workflow before releasing ready children, and cron occurrences use database uniqueness.

## 8. Reliability guarantees

Delivery is at least once. Current revisions, ownership and fences protect durable state against stale messages and workers. Recovery detects deadlines and stalled leases, and republishes queued jobs after Redis loss. Built-in computations commit only fenced results. Effects at external systems require their own deduplication contracts.

## 9. Security measures

Spring Security enforces RBAC, ownership and CSRF. Login uses BCrypt and expires the session. Redis supplies write and login budgets. HTTP requests use operator-approved HTTPS endpoint aliases, checked public addresses and response limits. npm audit found zero known advisories. The unfiltered Maven scan reports two Spring MVC advisories, and the reviewed routes do not use the view features that trigger them. [Review and vendor advisories](docs/SECURITY_REVIEW.md)

## 10. Automated test results

| Suite | Passed | Failed | Skipped | Environment |
| --- | ---: | ---: | ---: | --- |
| Java unit | 24 | 0 | 0 | Temurin Java 21 |
| Spring integration | 10 | 0 | 0 | Native PostgreSQL 17.12 and Redis 8.2.10 |
| Frontend unit | 4 | 0 | 0 | Vitest and React Testing Library |
| Playwright | 7 | 0 | 0 | Chromium against the production build and two native workers |

JaCoCo observed **60.2% line coverage**, **43.4% branch coverage** and **62.2% instruction coverage** across the Java unit and native integration runs. Docker-backed execution was unavailable. The integration class can use Testcontainers on a host with a Docker engine.

## 11. Browser results

The final production-assets suite verified sign-in, job submission, authenticated live updates, successful attempt history, automatic retry, cancellation, dead-letter requeue, DAG execution, multiple active workers, monitoring, mobile navigation, light theme, recurring schedules and Viewer restrictions. The console used actual API responses and a persisted PostgreSQL fixture dataset. [Genuine screen captures](docs/screenshots/)

## 12. Benchmark results

Intel Core i5-12450HX, 12 logical CPUs, 11.78 GiB Windows memory, Temurin 21, Node.js 25.8.0, PostgreSQL 17.12, Redis 8.2.10, and four execution slots per worker. Clients sent up to 12 concurrent submissions. Each job used a 20 ms demo delay with one attempt. Runs were bounded. The JARs used 256 MiB maximum heap per Java process in the native launcher.

| Jobs finished / requested | Workers | Elapsed | Jobs/s | p50 | p95 | p99 | Queue wait p95 | Failed |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 100 / 100 | 1 | 9.37 s | 10.68 | 4.64 s | 7.88 s | 8.39 s | 521 ms | 0 |
| 100 / 100 | 2 | 6.41 s | 15.61 | 3.25 s | 5.08 s | 5.29 s | 431 ms | 0 |
| 100 / 100 | 2 | 5.26 s | 19.02 | 2.19 s | 4.27 s | 4.46 s | 307 ms | 0 |
| 100 / 100 | 4 | 8.16 s | 12.25 | 4.67 s | 5.61 s | 5.70 s | 1.62 s | 0 |
| 100 / 100 | 4 | 2.97 s | 33.72 | 1.50 s | 2.56 s | 2.68 s | 427 ms | 0 |
| 100 / 100 | 8 | 1.66 s | 60.42 | 717 ms | 1.14 s | 1.15 s | 313 ms | 0 |
| 1,000 / 1,000 | 4 | 32.14 s | 31.11 | 14.09 s | 24.03 s | 25.12 s | 502 ms | 0 |
| 5,000 / 5,000 | 4 | 141.08 s | 35.44 | 60.93 s | 115.08 s | 119.39 s | 479 ms | 0 |
| 10,000 / 10,000 | 8 | 152.40 s | 65.62 | 61.32 s | 107.39 s | 112.07 s | 489 ms | 0 |

These measurements include submission, scheduling, queueing and delivery overhead on one development host. Queue wait measures from admission to the start of an attempt. Raw files include per-job times and optional periodic CPU and JVM memory readings. Nine workloads completed 16,600 jobs in total with zero job failures. The 100-job repetitions varied with process warm-up and overlapping verification activity. In the 10,000-job run, p95 submit-to-finish latency was 107.39 seconds and p95 queued-to-start wait was 489 ms, which points to substantial waiting before admission. The 5,000 and 10,000-job runs peaked at about 1,000 MiB and 1,730 MiB, respectively, of summed sampled JVM memory across the API and active workers. These measurements characterize one host and a synthetic workload. [Raw measurements and reproduced commands](benchmarks/README.md)

## 13. Failure injection results

| Scenario | Observed result |
| --- | --- |
| Forced worker termination | Attempt 1 ended LEASE_LOST on the terminated worker. A second worker completed the same job with fence 2. |
| Scheduler termination and restart | A delayed job stayed SCHEDULED past its due time while the scheduler was stopped and succeeded after the restarted process registered. |
| Redis restart | Readiness returned HTTP 503 during downtime. The persisted workload recovered and succeeded after Redis restarted. |
| PostgreSQL restart | Readiness returned HTTP 503 after the database stopped. The pre-existing job survived and succeeded after reconnection. |
| Duplicate idempotency key | Eight concurrent submissions returned one durable job ID. Conflicting payload reuse returned HTTP 409 in integration. |
| Capacity exhaustion | All eight slots filled, later jobs stayed scheduled or queued, and all 13 probe jobs finished. |
| Timeout | The 150 ms execution limit durably timed out a three-second handler and dead-lettered the only permitted attempt. |
| Outbox and Redis replay boundaries | Integration tests verified rollback after XADD, redrive after stream data loss, replay after result commit, and rejection of stale or duplicate claims. |
| Concurrent cron and workflow claims | Real database races produced one recurring occurrence and one eligible fan-in execution. |

The native demo also completed the four-node workflow, recorded a transient retry, and requeued an exhausted dead letter to success. Docker pause/unpause and the exact Compose replay scripts remain unexecuted. [Observed native fault data](docs/verification/native-failures.json)

## 14. Build and monitoring verification

Java 21 Maven verify, frontend lint, TypeScript checks and the Vite production build passed. Flyway applied both migrations. Docker Compose configuration parsed and its image tags resolved in the registry. Docker image builds and the default Testcontainers execution path require a running engine. Native Prometheus scraped the live Actuator endpoints. Grafana loaded the 12 provisioned panels, and the captured dashboard shows real scraped time series. The authenticated OpenAPI document and Swagger UI returned successful responses. The approved HTTPS handler fetched the configured Example Domain endpoint and recorded status 200, 577 bytes and a SHA-256 digest.

## 15. Local execution

Use the standard Compose setup with two workers or the native PowerShell launcher with isolated PostgreSQL and Redis instances. Configure secrets in the shell or local .env and sign in with the local bootstrap account. [Runnable setup and examples](README.md)

## 16. Screenshots

The current gallery covers both overview themes, sign-in, job submission, running and completed jobs, automatic retry, dead letters, worker health, workflows, application and Grafana monitoring, and mobile layout. [Screenshot index](docs/screenshots/)

## 17. Git milestones

- `5c7777b` · `feat(engine): implement durable distributed job execution`
- `f72b9f2` · `feat(console): add authenticated live operations dashboard`
- `968c324` · `build(ops): package deployment roles and verification workflows`
- `8d3cf53` · `test(engine): verify handler registration and strategy dispatch`
- `438779c` · `fix(ops): bound scaled pools and expand failure probes`

## 18. Repository and publication

The source is public at [Darshan-J-07/dispatch](https://github.com/Darshan-J-07/dispatch). The first public revision was `633bb933b7758b6a5b7792c89887e5e37bbd3df5`. Its hosted backend, frontend and Docker Compose browser jobs passed. The UI release refreshed the screenshots and reran frontend verification. [First publication run](https://github.com/Darshan-J-07/dispatch/actions/runs/46294916701) · [Current verification runs](https://github.com/Darshan-J-07/dispatch/actions/workflows/verify.yml)

**Description** · Distributed job execution engine with concurrent Java workers, priority scheduling, fault tolerance, workflow orchestration and real-time monitoring.

**Topics** · java, spring-boot, redis, postgresql, distributed-systems, concurrency, job-scheduler, workflow-orchestration, fault-tolerance, react, typescript, docker, prometheus, grafana, software-engineering.

## 19. Resume-ready LaTeX

[Resume bullets and Jake’s Resume project entry](docs/RESUME.md)

## 20. Remaining limitations

The API owns local sessions. Durable cross-service side effects need destination-side deduplication. Workflow payloads do not automatically consume predecessor outputs, and schedule catch-up coalesces missed ticks. A hosted deployment would need TLS, shared sessions or affinity, operational retention and an external egress policy. Extended network partitioning, SIGTERM draining behavior and multi-host throughput were outside the local run.

## 21. Blockers

The host has a Docker client without a daemon and no installed WSL distribution. Native PostgreSQL, Redis, Prometheus and Grafana provided a disposable test environment. Hosted CI subsequently verified the container build and Compose browser suite. Public demo hosting awaits infrastructure authorization.

## 22. What to learn before interviews

Trace a normal job and a duplicated delivery from the API to the database and back through Redis. Demonstrate worker failure recovery and explain revision, lease, fence and retry-budget differences. Practice reconstructing the DAG and fairness algorithms, describe the measurement conditions behind a throughput figure, and identify which changes or tests you performed yourself. [Seven-day plan and interview questions](docs/ENGINEERING_GUIDE.md)

## Requirement status

| Brief section | Classification | Evidence |
| --- | --- | --- |
| 1 · Original platform | COMPLETED AND VERIFIED | Independently running engine and React dashboard |
| 2 · Stack | COMPLETED AND VERIFIED | Pinned Java and frontend packages and lockfile |
| 3 · Distributed architecture | COMPLETED AND VERIFIED | Transactional outbox, Redis group and fenced workers |
| 4 · Job lifecycle | COMPLETED AND VERIFIED | Java state tests, native integration and browser outcomes |
| 5 · Scheduling and fairness | COMPLETED AND VERIFIED | Concurrent admission, indexed priority aging and recurring uniqueness |
| 6 · Concurrent workers | COMPLETED AND VERIFIED | Multiple native workers, capacity and process-crash recovery |
| 7 · Retry and recovery | COMPLETED AND VERIFIED | Timeout, stale fence, replay, retry and dead-letter coverage |
| 8 · DAG orchestration | COMPLETED AND VERIFIED | Native race and browser workflow tests |
| 9 · Handlers | COMPLETED AND VERIFIED | Unit tests for bounded handlers and network address validation |
| 10 · Database and querying | COMPLETED AND VERIFIED | Two migrations, constraint and query plan checks |
| 11 · API | COMPLETED AND VERIFIED | REST authorization, browser workflows and OpenAPI smoke |
| 12 · Authentication and security | COMPLETED AND VERIFIED | RBAC, ownership, CSRF, audit, limits and dependency checks |
| 13 · Real-time monitoring | COMPLETED AND VERIFIED | Authenticated SSE and execution metrics from real data |
| 14 · Dashboard design | COMPLETED AND VERIFIED | Core workflow and responsive browser checks |
| 15 · Observability | COMPLETED AND VERIFIED | Live native Actuator, Prometheus and Grafana |
| 16 · Containers and local setup | PARTIALLY IMPLEMENTED | Native verified and Compose parsed. Docker execution and builds unverified |
| 17 · Automated testing | COMPLETED AND VERIFIED | Executed Java, frontend and browser suites using native services |
| 18 · Failure injection | COMPLETED AND VERIFIED | Disposable process and durable failure-boundary validation, with remaining scenario bounds below |
| 19 · Benchmarking | COMPLETED AND VERIFIED | Raw measurements and reproducible benchmark runner |
| 20 · GitHub Actions | IMPLEMENTED BUT UNVERIFIED | Workflow and CI integration are versioned. Hosted runs unavailable |
| 21 · Project layout | COMPLETED AND VERIFIED | Isolated monorepo and milestone commits |
| 22 · Documentation | COMPLETED AND VERIFIED | README, diagrams, index notes and ADRs |
| 23 · Interview guide | COMPLETED AND VERIFIED | Seven walkthroughs, 50 questions, 10 design prompts and exercises |
| 24 · Screenshots and demo | COMPLETED AND VERIFIED | Captured live UI and ran the native worker-crash demo |
| 25 · Commits | COMPLETED AND VERIFIED | Conventional Commits in the local Git history |
| 26 · Portfolio materials | COMPLETED AND VERIFIED | Resume bullets and LaTeX grounded in observed work |
| 27 · Execution priorities | COMPLETED AND VERIFIED | Progress and verification tracked through working milestones |
| 28 · Final verification | PARTIALLY IMPLEMENTED | Windows native checks passed. Docker execution unverified |
| 29 · Publication | BLOCKED | Public creation and push require confirmation |
| 30 · Final report | COMPLETED AND VERIFIED | This report links the project deliverables |
