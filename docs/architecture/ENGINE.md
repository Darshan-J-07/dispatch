# Dispatch runtime architecture

## Service boundaries

One image runs the same Java 21 application with a different Spring profile in each process. The API accepts requests and produces read models. The scheduler makes eligible jobs visible for delivery. The delivery service publishes outbox records. Workers consume from one Redis consumer group. Recovery resolves timed-out or abandoned jobs and requests republication when queued rows outlive Redis delivery. PostgreSQL is shared by these roles. The browser talks to the API through the frontend proxy.

```mermaid
flowchart LR
    Browser --> Proxy[Frontend proxy]
    Proxy --> API
    API --> DB[(PostgreSQL)]
    Scheduler --> DB
    Delivery --> DB
    Delivery --> Redis[(Redis Streams)]
    Recovery --> DB
    Redis --> Worker1[Worker 1]
    Redis --> Worker2[Worker 2]
    Worker1 --> DB
    Worker2 --> DB
    Prometheus --> API
    Prometheus --> Worker1
    Prometheus --> Worker2
    Grafana --> Prometheus
```

## Job lifecycle

```mermaid
stateDiagram-v2
    [*] --> SCHEDULED
    SCHEDULED --> QUEUED
    RETRY_WAIT --> QUEUED
    QUEUED --> RUNNING
    RUNNING --> SUCCEEDED
    RUNNING --> RETRY_WAIT
    RUNNING --> FAILED
    RUNNING --> DEAD_LETTERED
    SCHEDULED --> FAILED: expired
    QUEUED --> FAILED: expired
    RETRY_WAIT --> FAILED: expired
    SCHEDULED --> CANCELLED
    QUEUED --> CANCELLED
    RETRY_WAIT --> CANCELLED
    RUNNING --> CANCELLED
    FAILED --> SCHEDULED: manual retry
    DEAD_LETTERED --> SCHEDULED: manual requeue
```

An immediate request is eligible as soon as submission commits. A future timestamp sets eligibility. A workflow child is persisted as scheduled with no eligibility time until its parents finish. The application uses UTC instants. The database decides claim and lease times. External job timeouts range from 100 ms to five minutes.

```mermaid
sequenceDiagram
    participant A as API
    participant P as PostgreSQL
    participant S as Scheduler
    participant O as Delivery
    participant R as Redis
    participant W as Worker
    A->>P: Job + idempotency key + history
    S->>P: Lock eligible row and commit queued state + outbox
    O->>P: Lock unpublished outbox item
    O->>R: XADD job ID and revision
    O->>P: Mark published and commit
    W->>R: XREADGROUP
    W->>P: Claim revision and commit fenced attempt
    W->>W: Execute handler
    W->>P: Persist fenced outcome and history
    W->>R: XACK and XDEL
```

## Scheduling and fairness

The scheduler observes recent worker capacity and subtracts current queued jobs from a global cap. It takes a PostgreSQL transaction advisory lock during admission to prevent replicas from double-counting capacity. A transaction selects at most 64 candidates per priority class using the partial due index, ranks those candidates by `available_at + (4 - priority) × 30 seconds`, and admits at most 64 with row locks. A low-priority job older than two minutes outranks new highest-priority arrivals, assuming eligibility, continuing capacity, and finite earlier work. An older job can still wait behind older jobs. Concurrent delivery and workers can start or finish jobs out of rank order.

With five priorities and batch size `B`, the scheduler examines up to `5B` index candidates in the normal case. Sorting this set costs `O(5B log(5B))` time and `O(5B)` memory. Index seeks and rows filtered by expiration add database work, and the separate capacity count costs work proportional to the current queue. Workers have bounded pools and acquire permits before local dispatch. Heartbeat snapshots lag, so global admission is an estimate and the local permit limit is the hard execution limit. The system currently leaves new jobs in PostgreSQL when capacity is absent.

## Worker failure recovery

```mermaid
sequenceDiagram
    participant A as Worker A
    participant P as PostgreSQL
    participant R as Recovery
    participant B as Worker B
    A->>P: Claim fence 1 and open attempt
    A--xP: Heartbeats stop
    R->>P: Mark attempt lease lost and set retry delay
    Note over P: Scheduler assigns a new delivery revision
    B->>P: Claim fence 2
    A-->>P: Late result with fence 1 is rejected
    B->>P: Commit result with fence 2
```

Each attempt carries an increasing fence independent of the retry-budget counter. Its owner, fence, lease and deadline must still match when completion is checked under a row lock. Recovery handles expired leases and database-enforced deadlines, marks the attempt outcome, and schedules a bounded retry or records a terminal outcome. Shutdown stops new reads, drains for up to eight seconds, and interrupts remaining threads. It waits at most two more seconds for interrupted tasks. The Docker worker gives the process a 40-second termination window. A lost process is recovered by lease timeout. Cancellation commits the terminal state immediately and cooperatively interrupts execution after the next worker check. Handler code that ignores interrupts may keep its thread until it returns, and fencing still rejects its result.

## Outbox and acknowledgement

```mermaid
flowchart TD
    A[Queue state and outbox commit] --> B{XADD accepted?}
    B -- No --> C[Outbox stays pending]
    C --> B
    B -- Yes --> D{Published marker committed?}
    D -- No --> C
    D -- Yes --> E[Read from consumer group]
    E --> F{Durable revision still eligible?}
    F -- No --> G[Acknowledge stale delivery]
    F -- Yes --> H[Claim and execute]
    H --> I{Fenced result committed?}
    I -- Yes --> G
    I -- No --> J[Lease recovery and pending reclaim]
    J --> E
```

Redis acts as a transport cache. A stream record carries the job primary key and the queued revision. The delivery loop locks pending outbox rows and publishes at least once. Failure after XADD and before committing the marker can create duplicate records. A result commit followed by a lost acknowledgement leaves a pending delivery. On replay the terminal database state prevents a new attempt. Workers reclaim older pending records and PostgreSQL redrives a queue revision if the stream loses data. Recovery removes idle Redis consumers only when their pending count is zero. A bounded stream can trim old records, so queued-state redrive remains necessary. Work already executed externally may repeat after a crash before result persistence. Pure handlers only commit to Dispatch's fenced result row. The approved HTTPS GET may be repeated after an ambiguous failure. An external destination would need its own stable operation key and atomic deduplication for stronger effects guarantees.

## Workflow dependencies and recurring jobs

```mermaid
flowchart LR
    root[Prepare] --> a[Checksum]
    root --> b[Analyze]
    a --> join[Report]
    b --> join
```

The normalized graph uses workflow node keys and directed prerequisite edges. Kahn's algorithm builds child adjacency lists and in-degrees, then drains a queue of zero in-degree nodes. A short output signals a cycle. This takes `O(V + E)` time and `O(V + E)` memory. Transactional reconciliation locks workflow rows, releases nodes only after all parents are terminal, and cancels eligible skipped nodes under the require-success policy. All-terminal mode proceeds after unsuccessful prerequisites, yet a workflow with an unsuccessful node still finishes failed. Dependent jobs use their own payload templates. Outputs do not implicitly flow between nodes.

Recurring schedules use Spring's six-field cron syntax in UTC. Manual retry of a recurring job locks the schedule first and requires all other occurrences to be terminal. A scheduler locks due rows, inserts the occurrence and advances the cursor in one transaction. The database enforces uniqueness on schedule ID and due timestamp. When a schedule falls behind, the engine emits at most one overdue occurrence and skips ticks while an older occurrence remains active. Pausing stops future occurrences while existing jobs keep their lifecycle.

## Database access paths

| Index or key | Reason |
| --- | --- |
| Partial due index on priority, available time, ID | Seeks the oldest candidates independently in each priority class |
| Partial queued, deadline, lease and expiration indexes | Locate capacity, expired work and durable redrive candidates without scanning terminal history |
| Owner, state, creation indexes | Filter the browsable job list and preserve deterministic pagination |
| Lowercased pattern indexes | Support case-insensitive prefix searches with or without an owner |
| Job attempt primary key and event index | Retrieve one job's attempts and timeline in order |
| Workflow node and edge keys | Prevent duplicate nodes and edges and support parent-state joins |
| Partial active schedules and occurrence uniqueness | Coordinate due rows and prevent duplicate occurrences |
| Outbox unique revision and partial pending index | Make revisions durable and find publishable records |
| Worker heartbeat and timestamp indexes | Select active workers and bound sampled heartbeat retention |
| Attempt finish and event time indexes | Drive latency aggregates and minute-bucket charts |

Job detail fetches the core record and lazily loads its two paginated histories. The workflow list uses one query for the page and a second grouped query for all counts on that page. The workflow detail uses fixed-size queries over a bounded DAG. Metrics include full-history owner aggregates and will need rollups for a large retained dataset. Offset pagination is bounded in the API and benefits from a future cursor design.
