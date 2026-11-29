# Dispatch engineering guide

Dispatch was developed with AI assistance. This guide explains the runtime, key code paths, concurrency model and operational signals.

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
