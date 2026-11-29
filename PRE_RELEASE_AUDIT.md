# Dispatch pre-release audit

This audit records the Spring Boot 3.5 baseline. See the [release readiness record](docs/RELEASE_READINESS.md) for the subsequent Spring upgrade and current publication status.

**Release verdict · READY WITH DOCUMENTED LIMITATIONS**

The audited source is suitable for a GitHub source release after the owner approves publication and reviews the author-email exposure. Native verification passed. A hosted deployment still needs a patched Spring release line and an observed Docker and CI run.

## 1. Files and components inspected

- [JobStore](backend/src/main/java/io/dispatch/engine/JobStore.java), [WorkerEngine](backend/src/main/java/io/dispatch/engine/WorkerEngine.java), [WorkerStore](backend/src/main/java/io/dispatch/engine/WorkerStore.java), [OutboxPublisher](backend/src/main/java/io/dispatch/engine/OutboxPublisher.java), [RedisDelivery](backend/src/main/java/io/dispatch/engine/RedisDelivery.java), [WorkflowStore](backend/src/main/java/io/dispatch/engine/WorkflowStore.java), and both scheduling loops.
- [RetryPolicy](backend/src/main/java/io/dispatch/domain/RetryPolicy.java), [Dag](backend/src/main/java/io/dispatch/domain/Dag.java), [HandlerRegistry](backend/src/main/java/io/dispatch/handlers/HandlerRegistry.java), [initial schema](backend/src/main/resources/db/migration/V1__dispatch.sql), and [lookup indexes](backend/src/main/resources/db/migration/V2__job_lookup.sql).
- Spring Security, account bootstrap, controllers, ownership queries, SSE, the HTTPS handler, the React console and its browser tests.
- Dockerfiles, Nginx, Compose, environment samples, GitHub Actions, build manifests, Git history, evidence files, and the README, project report, engineering guide, and resume.

## 2. Bugs discovered

The table records application, deployment, and measurement defects found in the source and configuration.

## 3. Severity

| ID | Severity | Finding | Resolution |
| --- | --- | --- | --- |
| SEC-1 | Medium | Unauthenticated CSRF issuance allocated a server-side session for each new browser. | Pre-login CSRF uses a host-only cookie. Authenticated mutations retain session-bound tokens. |
| SEC-2 | Medium | One authenticated session could occupy all live connections. Established streams could wait until their normal timeout after logout. | Four connections per session, 64 total, and a session check before every send. Invalidated or rotated sessions close on the next send. |
| SEC-3 | Low | The application relied on a declared length or chunked encoding signal for write size checks. | Writes with a declared media type now require a bounded length. The reverse proxy also enforces an independent body limit. |
| ENG-1 | Medium | Manually retrying a previously failed scheduled job could overlap a newer active occurrence. | Retry and occurrence creation lock the recurring schedule before job mutation and check for another active occurrence. |
| ENG-2 | Medium | Historical Redis consumer identities accumulated on worker restarts, even after their deliveries were gone. | Periodic atomic cleanup removes only idle consumers with zero pending messages. |
| ENG-3 | Medium | A late heartbeat could restore an already draining/offline worker's capacity. Executor rejection or discarded shutdown tasks could leave permits checked out. | Worker status advances monotonically. Rejected and discarded tasks return their permits; deliveries remain recoverable. |
| ENG-4 | Low | Admission ranked a candidate set without repeating the eligibility predicate on the job rows it locks. Independent maintenance work shared the same scheduled callback. | Admission rechecks current eligibility on the locked rows. Recovery, redrive, recurring materialization, and workflow reconciliation run independently. |
| OPS-1 | Medium | Nginx pinned the API address resolved at startup. CI could upload Playwright captures containing fixture credentials. | Runtime DNS resolution refreshes the API address. CI omits browser captures. Backend containers have a configurable memory ceiling and workers have a longer termination budget. |
| HTTP-1 | Low | Completed HTTPS calls left cancelled deadline tasks queued until their scheduled time. | The timer executor removes cancelled deadlines immediately. |
| PERF-1 | Low | Historical benchmark elapsed time included monitoring preflight, and the files lacked exact phase boundaries. | New runs save explicit start/finish times, admission timestamps, API acknowledgement times, and poll counts. Initial resource sampling runs before the clock starts. |

## 4. Fixes and distributed correctness

- Scheduler admission serializes the capacity read with a PostgreSQL transaction advisory lock, rechecks eligibility on job rows, and commits the queued state, revision, history, and outbox together.
- Spring calls the public transactional methods through injected beans. Private helper calls use the established transaction and carry no independent propagation assumptions. Workflow creation, occurrence insertion, and workflow cancellation use unannotated JDBC helpers within their caller's transaction.
- Publication keeps the outbox row locked while issuing Redis XADD and commits the marker afterward. A 10-second database transaction timeout bounds continued database work. An ambiguous publication can produce duplicates. A claim or outcome commits before acknowledgement, and replay or stale transport cannot commit a newer attempt. PostgreSQL redrive recreates delivery after Redis loss.
- Claims, renewals, outcome writes, and recovery serialize on the job row. The database clock is consulted after acquisition for lease and result validation. The execution deadline stays fixed across lease renewal. Fence and attempt numbers increase across claims, including after a manual requeue.
- Queue selection and deadline recovery use skip-locked acquisition. Workflow cancellation locks its workflow and then jobs in ID order. Recurring retry and occurrence creation take the schedule lock first. The audited paths showed no inverse workflow or schedule lock order. Normal database retry and deadlock handling remain operational concerns at higher concurrency.
- Workflow policies release dependent nodes only after required parent states. Cancellation fences in-flight work and preserves child terminal states. Retrying an entire workflow means submitting another graph. Recurring schedules coalesce overdue ticks, skip overlapping active work, and enforce unique scheduled timestamp pairs.
- Worker shutdown stops reading and drains for up to eight seconds. It then interrupts tasks and waits up to two more seconds. Interrupt-aware handlers stop cooperatively. Other handler code can retain its thread until it returns, and database deadlines, state, and fencing reject late results. The Java shutdown test exercised the lifecycle method. Container signal delivery remains unverified.

## 5. Remaining vulnerabilities and security assessment

Both reported OSV findings concern `org.springframework:spring-webmvc:6.2.19`. The scanner reports package-level matches. Spring's published severities below reflect its feature-specific analysis.

| Advisory | Vendor severity and execution conditions | Dispatch applicability and remediation |
| --- | --- | --- |
| CVE-2026-47890 / GHSA-j9f9-w8pj-32f8 | Low. SSE renders view fragments containing attacker-controlled streamed data. | Dispatch uses a constant SseEmitter invalidation and separately authorizes REST reads. The application does not render view fragments in this stream. Spring lists 7.0.9 as the OSS fix, 7.0.8.1 as enterprise, and 6.2.20 as enterprise. [Spring advisory](https://spring.io/security/cve-2026-47890/) |
| CVE-2026-47884 / GHSA-pc63-qcmh-9cmg | Medium. An implicit catch-all MVC view mapping resolves an XsltView. | Dispatch uses explicit REST routes and configured Swagger UI resources. Source and configuration contain no XSLT resolver or implicit XSLT route. Spring lists the same fix versions for the current branches. [Spring advisory](https://spring.io/security/cve-2026-47884/) |

Spring Framework 6.2.19 is the last OSS release of that branch identified by the vendor. For a supported hosted release, use a compatible licensed 6.2 patch or upgrade Spring Boot and Framework together to an OSS line with the fixes. Run this suite again after upgrading. The audit retains the unfiltered scan and found neither vulnerable feature path in Dispatch. [Spring Framework release announcement](https://spring.io/blog/2026/06/08/spring-framework-7-0-8-and-6-2-19-available-now/)

The fresh CycloneDX SBOM contained 121 packages. Unfiltered OSV scanning exited 1 with these two findings and displayed CVSS 9.8 for each. That scanner result remains a failing dependency gate. The vendor describes the feature-specific risks above. npm audit reported zero advisories in the resolved frontend dependency graph.

Ownership, anonymous access, Viewer mutations, login rotation, old-CSRF rejection, configurable CORS, and body/rate limits were tested locally. SQL values are bound, sorting is selected from fixed orders, and React renders job fields as text. Authenticated SSE contains a constant only. The HTTPS handler accepts an operator-defined exact HTTPS alias, selects only checked public IPv4 addresses at socket resolution, blocks redirects, and bounds connection and response time and response bytes. Its timer and connection controls supplement an outbound firewall in a hosted environment. Address and alias checks used local fixtures and no external target probing.

## 6. Git secret and privacy scan

Gitleaks scanned the complete local history with redaction enabled and reported no leaks. A separate history scan found no tracked local absolute Windows or home paths, private-key markers, or credential-style bearer headers. The tracked inventory and ignore rules exclude runtime logs, dumps, PID files, environment files, and build output. Benchmark IDs and payloads are synthetic. Eleven PNGs were checked for embedded text and EXIF chunks, and the submission and worker screenshots were inspected for credential and workstation details. No sensitive contents were found in those checks.

The history uses a regular Git author or committer email. A public push would expose the existing metadata. Review that privacy choice before publication. History was preserved, and the earlier loopback API and workers that used shared test credentials were stopped before the isolated audited stack started.

## 7. Complete automated test results

Baseline counts were checked against the saved Maven, Vitest, and production browser outputs. The initial suite reported 24 Java unit, 10 native integration, 4 frontend unit, and 7 Playwright tests.

| Audit suite | Passed | Failed | Skipped | Environment |
| --- | ---: | ---: | ---: | --- |
| Java unit | 26 | 0 | 0 | Java 21, including worker interruption and graceful drain |
| Spring integration | 18 | 0 | 0 | Real PostgreSQL 17.12 and Redis 8.2.10, isolated test schema and Redis DB |
| Frontend unit | 4 | 0 | 0 | Vitest and React Testing Library |
| Playwright | 8 | 0 | 0 | Chromium against the compiled frontend and native two-worker backend |

Maven verification, frontend ESLint and type checking, the Vitest run, and production compilation passed. The audit added state and transport regressions, real Redis pending-entry cleanup, deadline and drain tests, workflow cancellation, recurrence and overlap tests, and real-session security checks. Testcontainers remains the default integration path on Docker-capable hosts.

## 8. Browser and live failure verification

Eight Playwright cases exercised sign-in and sign-out, job submission and history, cancellation, retries and dead-letter requeue, workflow creation and visualization, worker monitoring, recurring schedule edits, stream reconnection, Viewer restrictions, mobile navigation, and both themes. The additional production navigation smoke exercised all eight navigation links, a job search with no matches, worker details and theme switching. It recorded zero page or JavaScript errors, server errors, and unexpected failed requests. The signed-out cookie and unauthenticated stream checks returned HTTP 401.

Native failure injection terminated an active worker and observed fence 1 end as LEASE_LOST. A different worker completed the same job under fence 2. A delayed job stayed SCHEDULED while the scheduler was stopped past its due time and succeeded after the scheduler returned. Redis and PostgreSQL restarts each produced HTTP 503 on readiness during downtime. Both pre-existing jobs succeeded after reconnection on the first attempt. The integration suite also removed Redis stream data and confirmed redrive from PostgreSQL. [Audit evidence](docs/verification/pre-release-evidence.json)

## 9. Coverage

JaCoCo recorded **73.4% line** (907/1,235), **52.7% branch** (371/704), and **72.1% instruction** (6,285/8,716) coverage. These figures come from JaCoCo across Java unit and native integration tests. Frontend and browser coverage figures were outside this run.

## 10. Benchmark verification

All nine historical files were independently recomputed for accepted and terminal counts, distinct IDs, individual latencies, nearest-rank percentiles, and throughput from the recorded duration. They contain 16,600 successful jobs. The largest run matched 10,000 distinct PostgreSQL job rows, 10,000 first-attempt successes, and eight distinct worker IDs. It used four slots per worker, 12 concurrent submitters, and a synthetic 20 ms handler on one Windows host. [Raw workload records](benchmarks/results/)

| 10,000-job measure | Independently checked result |
| --- | ---: |
| Recorded duration and throughput | 152.403 s and 65.62 jobs/s |
| First recorded submission to last completion | 150.861 s and 66.29 jobs/s |
| End-to-end p50 / p95 / p99 | 61.321 s / 107.385 s / 112.068 s |
| Raw queued-to-start p95 | 489 ms |
| PostgreSQL recorded submission span | 37.600 s |
| PostgreSQL admission span | 150.395 s |
| PostgreSQL p95 before admission | 107.059 s |
| PostgreSQL p95 queued-to-start / execution | 488 ms / 45 ms |

The 1.542-second elapsed-time difference comes from time before the first recorded submission, including historical monitoring preflight. The PostgreSQL and raw queued-to-start figures differ by timestamp precision. The burst arrived faster than work was admitted. Most of the p95 delay accumulated in the durable scheduled backlog. A capacity snapshot, bounded admission, publisher and worker polling cadence, and per-job database work can all affect that rate. Historical events localize the delay and do not establish the individual CPU cost of each subsystem. The runner's repeated OFFSET pages and the active UI's periodic refetches add query work. The observed data did not justify changing scheduler parameters or lookup SQL.

A warm-up and three measured 100-job repetitions were run on each revision with two workers, four slots each, 12 clients and the same 20 ms handler. All six measured workloads completed without job or submission failures.

| Revision | Jobs/s across three runs | End-to-end p95 across three runs |
| --- | --- | --- |
| Baseline | 16.46, 18.56, 15.58 | 5.436 s, 5.214 s, 6.032 s |
| Audited | 12.53, 17.82, 13.52 | 7.514 s, 5.086 s, 6.997 s |

The audited repetitions had a lower observed median rate (13.52 vs. 16.46). The ranges overlap. The baseline stack had already run the larger workloads, while the audit used a fresh schema and process set. These small burst runs show variance and do not isolate a code-level regression or establish a scaling gain. [Measurements and native evidence](docs/verification/pre-release-evidence.json)

## 11. Docker verification status

The Compose CLI normalized the final file successfully. Both Dockerfiles and all service definitions were reviewed. PostgreSQL, Redis and management ports are private to Compose. The frontend and optional Grafana bind to loopback. Images are versioned, stateful services use volumes, readiness gates startup, and worker replicas avoid fixed host ports. The backend uses a configurable memory limit. Docker Desktop exposed a client but no running Linux engine. Container builds, runtime health and scaling checks, Nginx in its container, and Docker graceful termination remain unverified. Windows and WSL configuration were left intact.

## 12. GitHub Actions readiness

Push, pull request, and manual triggers use read-only repository permissions. The pipeline verifies Maven and Testcontainers, resolved dependencies, locked npm dependencies, frontend lint/types/tests/build, image builds and Compose readiness, and Chromium with its system dependencies. CI generates disposable masked credentials and tears down test volumes. Hosted execution awaits publication. The Maven vulnerability step will report the two retained package-level findings as a nonzero scan result.

## 13. Documentation and resume verification

README startup and usage, architecture diagrams, baseline and audit measurements, image references, ADRs, and the engineering guide were compared with the source and evidence. The four-bullet resume section uses local, defensible results. Before using those claims, trace queue admission and commit ordering, duplicate delivery and fencing, recurrence and fan-in, worker cancellation, and the limits of the synthetic benchmark. Preserve the AI-assisted attribution and describe your personal work accurately. [Resume and LaTeX](docs/RESUME.md) · [Engineering guide](docs/ENGINEERING_GUIDE.md)

## 14. Final audited source SHA

`c0bceb8b6cc79645ad5147fd6676840619e47277`

The report is committed after the verified source revision. The handoff identifies the final checkout HEAD.

## 15. Remaining limitations

- Native verification does not establish actual container builds, Docker signal handling, or hosted CI.
- Delivery is at least once. External side effects need destination-side idempotency. Cancellation is cooperative.
- Rate budgets can reset when Redis loses data. The reverse proxy currently shares its source-address login budget across clients and should be paired with trusted ingress controls for hosting.
- Aggregate chart queries and scheduled job history can grow with sustained workloads. The single-node PostgreSQL/Redis deployment is not a high-availability design.
- The retained Maven 6.2 advisories need a supported framework upgrade for a clean dependency gate.

## 16. Recommended publication decision

Approve source publication only after acknowledging the existing Git author-email exposure, the two retained advisory reports, and the unverified Docker and hosted CI paths. Keep the Maven scan active. Require a compatible Spring upgrade and actual container and CI verification before making a hosted-readiness claim.
