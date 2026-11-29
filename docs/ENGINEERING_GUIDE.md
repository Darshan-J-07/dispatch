# Dispatch engineering guide

Dispatch was developed with AI assistance. Use this guide to trace the implementation, reproduce the tests, and identify contributions you can describe from direct experience. Keep a record of your own changes and experiments before using this project in interviews.

## Start with the runtime

Spring Boot composes controllers, repositories, security filters, and background components into an application context. Constructor injection makes their dependencies explicit. The same application is running in several processes when it uses different Spring profiles. Inspect `DispatchApplication`, `DispatchSettings` and `application.yml` to see startup validation, profile flags, setting defaults and management ports.

A web request reaches Tomcat before Spring Security evaluates the session, CSRF token and roles. Spring MVC converts a JSON body into a transport record, then invokes the endpoint. The controller calls a transactional store. JDBC parameter binding separates query values from SQL. The transaction commits when the proxied method returns. JPA handles the account entity. The queue engine retains explicit SQL so locking and update conditions remain visible.

Redis is an in-memory data store with persistence options. Dispatch uses a stream, a single consumer group and a pending-entry list. A Redis message references durable state through a PostgreSQL job ID and revision. API request budgets use short Redis counters. Redis outages delay delivery and write admission while the database preserves jobs.

## Follow the code

### 1. Submit and execute a job

Open `api/DispatchApi.java` and trace `submit` through `HandlerRegistry.validate` to `JobStore.submit`. Inspect `JobStore.schedule` for the priority query and outbox insert. `OutboxPublisher.publish` calls `RedisDelivery.publish`. Workers call `WorkerEngine.receive`, fetch a stream record, and pass it to `JobStore.claim`. The registered handler returns JSON and `finish` persists it before acknowledgement. Open the console's Jobs page and the corresponding attempt and event endpoints.

### 2. Submit the same request twice

In `DispatchApi`, the fingerprint canonicalizes object keys before hashing. In `JobStore.submit`, the account-key uniqueness constraint arbitrates concurrent transactions. A losing request waits for the winning transaction and then reads its committed mapping. Follow `V1__dispatch.sql` to the deferrable reference so the key reservation and job insert can commit together. Change one payload field and reproduce the conflict.

### 3. Recover a crashed worker

Review `WorkerEngine.heartbeat`, `JobStore.renew`, `JobStore.recover` and the recovery loop. Use `scripts/demo.mjs` to terminate a disposable worker process and inspect the LEASE_LOST attempt. Compare the old and new fences. The result check uses the database clock after acquiring the row lock.

### 4. Retry a failed execution

Submit a `demo` job with `failFirst: 1`. The registry maps the exception to a retryable outcome. `JobStore.fail` invokes `RetryPolicy`, then records a durable retry time. The scheduler sees the job again when it is due and advances the revision. Compare history timestamps to the configured delay bounds.

### 5. Execute a workflow

Start at `domain/Dag.java` and watch Kahn's algorithm compute indegrees and child lists. `WorkflowStore.create` writes the workflow, jobs, and dependency edges atomically. `WorkflowStore.advance` inspects committed parent outcomes and conditionally releases the children. Walk the default fan-out and fan-in graph in the frontend and inspect the timestamp on its join job.

### 6. Race two workers for a claim

Read `DispatchIT.oneOfTwoWorkersClaimsAndLeaseRecoveryFencesOldResult`. Both callers begin together. The PostgreSQL row lock orders the two critical sections. At most one obtains the current revision. Force expiry through the test fixture and observe the old result being rejected once a newer fence claims the job.

### 7. Exhaust and requeue a dead letter

The demo test uses one allowed try and a deliberate transient failure. `JobStore.fail` sees that the retry budget is exhausted. The dead-letter API and console expose the job. `JobStore.retry` resets the budget, keeps attempt history, and changes eligibility so another lease can be issued.

## Concurrency and algorithms

A race is concurrent access that can produce an incorrect interleaving, such as two workers accepting a delivery. A deadlock is a cycle of waits. PostgreSQL detects deadlocks and aborts one participant. Use consistent lock acquisition order across code paths, keep transactions short, and make scheduled work safe to rerun. Java thread safety and database correctness address different scopes. A semaphore limits one process. A database row lock orders all replicas.

For a pool of capacity C, bounded local execution uses O(C) active thread and task bookkeeping. A hash map indexes active attempts by lease and supports expected O(1) lookups. Kahn's algorithm costs O(V + E) time and space. The prime handler's sieve uses O(n) memory and O(n log log n) time. The word count builds a frequency map in expected O(n) time for tokens and sorts U distinct terms in O(U log U) time. Retry arithmetic is constant time with a configured ceiling. Review the [scheduler, SQL indexes and workflow diagrams](architecture/ENGINE.md) for database-side complexity and access shapes.

## Observability, containers and CI

Actuator publishes readiness, liveness and Prometheus metrics separately from the app entry point. Micrometer timers record execution and queue delays, and persisted database aggregates supply metrics after restarts. Grafana is a consumer of Prometheus metrics. Structured logs attach job, worker, attempt, workflow and request correlation data where available. Diagnose a worker by correlating its UUID and fenced attempt across records.

Docker images package the backend JAR and compiled frontend. Compose gives services local DNS and persistent database volumes. GitHub Actions runs the source checks, disposable integrations and Compose-based browser smoke tests. Compare a green unit run with a whole verification run that includes infrastructure. Inspect actual test output when a runtime dependency is missing.

## 50 project interview questions

1. **Why split long-running jobs from request threads?** Out-of-band execution keeps API latency and thread occupancy independent of handler runtime. Job IDs and durable status let clients observe progress.
2. **How does Spring Boot start Dispatch?** DispatchApplication builds the context, binds validated settings, loads matching profile beans, initializes infrastructure, and registers the scheduled loops.
3. **What is dependency injection in this project?** Spring supplies constructor dependencies such as JdbcTemplate and HandlerRegistry. Each class declares what it needs, and tests can supply alternatives.
4. **Why run one JAR with profiles?** Roles can be deployed and scaled independently while sharing models and SQL. Release changes can be coordinated as one artifact.
5. **What happens on a REST mutation?** Security filters establish authentication and check CSRF. MVC binds a DTO, then the controller validates and calls a transactional store before forming the response.
6. **Why keep DTOs separate from persistence?** The API decides what fields a client can see and accept. Persistence classes and schema details can evolve with fewer API changes.
7. **How are permission checks layered?** Spring Security restricts writes to Administrator and Developer roles. Stores and read queries also compare ownership for every job and workflow.
8. **How are passwords protected?** Bootstrap secrets come from the environment. PostgreSQL stores BCrypt hashes and role mappings. Spring rotates the session ID on successful login.
9. **What does CSRF protect here?** Browsers automatically send session cookies. Login uses a host-only CSRF cookie and a corresponding token. Authenticated mutations require the token from that session, and successful login rotates the session ID.
10. **What does the rate limiter count?** It increments a Redis key with a shared expiration. Login attempts use a remote-address bucket and authenticated writes use an account bucket. Restarting Redis can reset counters.
11. **Why use PostgreSQL as the source of truth?** Transactions and constraints serialize changes across processes and keep job, attempt, history and outbox state consistent.
12. **Where is JPA used?** Account lookup uses a Spring Data JPA repository. The scheduling and worker paths use JDBC for explicit PostgreSQL locking and bulk SQL.
13. **What problems do migrations solve?** Flyway applies ordered, recorded schema changes to existing databases. New installs and upgrades use the same definitions.
14. **What is a transaction isolation level?** It defines the visibility of concurrent transactions. Under PostgreSQL Read Committed each statement sees a current committed snapshot. Row locks provide the stronger guarantees needed for selected records.
15. **Why use row locking during a claim?** Two workers may observe the same ready revision. Locking the row makes one claim commit first, after which the next contender sees RUNNING.
16. **What does SKIP LOCKED do?** A claiming statement can bypass rows another transaction already owns and proceed with available rows. This is appropriate for queue selection and changes the view the query returns.
17. **Why does the scheduler use an advisory lock too?** Row locks prevent duplicate selection. The transaction advisory lock also serializes global capacity estimation and admission across scheduler replicas.
18. **What database access does the due index accelerate?** Its priority and available time columns locate oldest due candidates per priority. Partial indexing omits terminal rows from this access path.
19. **What drives offset pagination cost?** Deep offsets require the database to walk preceding rows. This design caps page ranges and can move to indexed cursor pagination later.
20. **How does the workflow list avoid N+1 queries?** It reads one page, then loads all page-level node counts with one grouped query over those workflow IDs.
21. **How does priority aging work?** A priority-dependent constant is added to eligibility time. A sufficiently old low-priority job then outranks a new high-priority job.
22. **What is the scheduler's selection complexity?** With P priorities and B candidate rows per priority it ranks at most P × B records in O(PB log(PB)) time and O(PB) space, plus index access and shared capacity queries.
23. **How is capacity bounded?** A semaphore and a bounded executor prevent a worker from running more handlers than configured. Admission observes heartbeat-advertised free slots and a global queue cap.
24. **Why can the admission count lag?** Worker availability changes between heartbeat writes. Local executor permits are authoritative for process concurrency.
25. **What makes Redis Streams different from Redis Pub/Sub?** Streams retain records and consumer-group pending entries. Pub/Sub only delivers to connected subscribers when a message is published.
26. **What is the Redis pending-entry list?** A consumer group's record of delivered entries awaiting acknowledgement. A worker can reclaim entries that have remained idle.
27. **What is the transactional outbox?** A PostgreSQL row created in the same transaction as queue admission. A separate delivery loop uses it as durable intent to write to Redis.
28. **Why can publishing produce two Redis messages?** Redis may accept XADD before PostgreSQL records the published timestamp. A retry republishes the same job revision.
29. **What is at-least-once delivery?** A valid queued job can be presented more than once. The engine retries ambiguous delivery and reconciles lost messages from durable state.
30. **What is the difference between duplicate submission and duplicate delivery?** Submission is deduplicated by account and request key. Delivery is deduplicated by state, revision and the atomic claim.
31. **What resolves a same-key different-body request?** Canonicalized JSON is hashed. The unique account-key row identifies the original job, and a hash mismatch is rejected with HTTP 409.
32. **Why does the message include a queued revision?** A job can return to the queue after a retry. The old stream message cannot claim a later incarnation of that job.
33. **What is a lease?** A short-lived ownership record renewed by a healthy worker. Recovery can safely move a job forward when its lease expires.
34. **How does the fence differ from the lease?** The lease limits how long a claim is valid. The fence distinguishes one claim from every earlier claim even after another worker owns the row.
35. **Why read the clock after acquiring the row lock?** A wait for the lock could cross the deadline. The claim, renewal or completion must evaluate the database clock while ownership is serialized.
36. **What happens when a worker stops responding?** Lease expiry finalizes its attempt as LEASE_LOST. Recovery issues a delayed retry or a terminal outcome and stale completion is rejected.
37. **What is the failure mode when PostgreSQL becomes unavailable?** State changes cannot commit and workers cannot establish durable claims. Pending messages or queued rows remain available for recovery after the database returns.
38. **What happens after Redis loses its data?** The worker recreates the group. Recovery reopens publication of stale queued revisions. PostgreSQL still holds job state, attempts and the outbox.
39. **Why acknowledge after committing an outcome?** If acknowledgement is lost, the record can be replayed safely. A prior durable claim or terminal state tells the replay that it cannot advance that revision.
40. **Why does cancellation use interruption and fencing?** An interrupt asks the executing thread to stop. A durable transition and fence check prevent a result from overwriting cancellation if the thread keeps running.
41. **What is equal jitter?** Choose randomly between half the capped exponential delay and the cap. The spread reduces simultaneous retries and the floor avoids immediate retry loops.
42. **How do permanent and transient failures differ?** A permanent handler validation or execution failure ends the job as FAILED. Retryable errors consume a finite budget and exhaust into DEAD_LETTERED.
43. **Why keep two attempt counters?** The current retry budget can reset on manual requeue while the attempt number and fence must remain monotonically increasing for history and safety.
44. **How is a workflow DAG stored?** Each named node maps to a job, and edges reference the node and its prerequisites in a normalized table.
45. **How does Kahn's algorithm detect cycles?** It repeatedly removes a zero-in-degree node and decreases its children's in-degree. If fewer than V nodes are removed, remaining nodes contain a cycle.
46. **What prevents duplicate fan-in scheduling?** Workflow rows are locked during reconciliation. Releasing a child also conditions on its scheduled state and null eligibility.
47. **How do recurring jobs avoid duplicates?** The scheduler locks the due schedule row. It inserts one occurrence and updates next_at in the same transaction, backed by unique schedule and due-time columns.
48. **How are handlers discovered and bounded?** Spring registers JobHandler beans in a name-indexed registry. Inputs and outputs are bounded, and handlers run under deadline and worker permit limits.
49. **What metrics belong in Prometheus labels?** Use low-cardinality values such as outcome and monitored instance. Job, workflow and worker UUIDs belong in structured logs and database history.
50. **Why distinguish unit, integration and browser tests?** Unit tests isolate pure rules and handlers. Integration tests exercise real PostgreSQL and Redis behavior. Browser tests cover the real authenticated user journey through the frontend.

## 10 system design questions

1. **How would you scale the scheduler and workers for a tenfold larger workload?** Start with a workload model and measured limits. Price scheduler admission, Postgres writes and handler CPU separately. Increase worker concurrency only while other bottlenecks leave headroom. Consider partitioning queue admission by workload or tenant.
2. **How would you support a slow downstream API?** Apply per-destination pools and budgets, timeouts, circuit breaking and exponential retry. Study retry load amplification. Have the destination deduplicate a stable operation key.
3. **How would you prevent noisy-neighbor effects in a multi-tenant service?** Introduce per-tenant backlog limits, weighted fair admission, concurrency quotas, explicit ownership, and scoped API budgets. Publish capacity and wait metrics by a bounded grouping.
4. **How would you scale an authenticated API to several replicas?** Move sessions to a shared store or use affinity with a clear failover model. Keep ownership in SQL. Ensure SSE reconnects cleanly through a load balancer and avoid duplicate global metrics.
5. **What would support workflow outputs as downstream inputs?** Persist typed output metadata under versioned schemas, validate references at submission, snapshot resolved inputs once on release, and store large payloads with immutable content IDs.
6. **How would you move job history to long retention?** Separate online operational tables and archival storage. Partition events by time, preserve attempt lookups, introduce rollups for metrics and use cursor pagination.
7. **What changes for high availability across regions?** Give each job an authoritative region or use a consensus-backed database. Model quorum latency, failover fencing, routing, regional clocks and remote replication carefully.
8. **How would you add job handlers owned by teams?** Version handler contracts, isolate resource and network permissions, sign trusted artifacts, and run them out of process with cancellation, per-handler resource controls and capability-based access.
9. **Where can exactly-once effects be achieved?** Within one transactional database by co-committing effects with an idempotency record. Across independent systems, require destination support or design compensations and reconciliation.
10. **How would you prove a throughput claim in an interview?** Show raw measurements, describe arrival pattern and latency, report warmup and repeat variability, separate bottlenecks, and explain what the workload does and does not represent.

## Common follow-ups

- Draw the persisted records after a crash immediately before and immediately after XADD. Explain which records can repeat.
- Pick a job that timed out and distinguish the PostgreSQL state transition, the interrupted thread and the final Redis acknowledgement.
- Explain why a Java mutex on the scheduler does not coordinate a second process.
- Give one concrete query plan where the right partial index helps and one where the optimizer appropriately chooses a sequential scan.

## Seven-day study plan

| Day | Work | Evidence to produce |
| --- | --- | --- |
| 1 | Launch the stack, submit two handlers and walk through a request | Draw the API and database flow from memory |
| 2 | Trace Flyway, constraints, JDBC and transaction boundaries | Explain why each write belongs in its transaction |
| 3 | Read Redis streams and play back one duplicate | Show the difference between a stream record and a durable claim |
| 4 | Inspect worker pools, heartbeats, lease expiry and stale fences | Reproduce a worker exit and explain the attempt sequence |
| 5 | Trace priorities, retries, recurring jobs and Kahn's algorithm | Work through a priority ranking and a DAG by hand |
| 6 | Run tests and a benchmark | Explain one expected bottleneck and one measurement limit |
| 7 | Give a ten-minute walkthrough and answer system design questions | Record your own change and the test that verifies it |

## Independent exercises

1. Implement a top-K word-frequency result using a bounded heap. Compare its complexity and verify ties with deterministic examples.
2. Add a keyset pagination endpoint and compare PostgreSQL plans at shallow and deep offsets.
3. Write an integration test for cancellation racing with a worker outcome.
4. Add a workflow node whose input explicitly references a predecessor output. Validate the contract at creation and test fan-in.
5. Add a cooperative handler which periodically checks interruption and benchmark its cancellation latency.
6. Run a workload with different service times and explain which throughput figures transfer to the new workload.
7. Add a metric for expired leases with bounded labels and verify it after a disposable worker failure.

## Interview readiness checklist

- [ ] Run the stack and a crash-recovery demo without outside help.
- [ ] Explain every application role and where the durable state lives.
- [ ] Trace submission, delivery, retries, and workflow release through representative source files.
- [ ] Explain the outbox failure windows and at-least-once semantics.
- [ ] Derive the scheduler ranking, Kahn's algorithm and heap/sieve complexities.
- [ ] Demonstrate an authenticated write, a rejected Viewer write and a rejected stale result.
- [ ] Cite observed test and benchmark counts with hardware and workload context.
- [ ] Describe your own verified modifications, review and learning accurately.
