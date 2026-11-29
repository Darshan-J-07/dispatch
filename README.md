# Dispatch

Dispatch runs scheduled and long-running work outside request threads. PostgreSQL owns job state, Redis Streams transports deliveries, and independent Java workers execute registered handlers. The React console provides live job, workflow, worker and throughput views.

![Dispatch console with verified local jobs](docs/screenshots/overview.png)

[Screen gallery](docs/screenshots/README.md) · [Quick start](#quick-start) · [Architecture](docs/architecture/ENGINE.md) · [Engineering guide](docs/ENGINEERING_GUIDE.md) · [Project report](PROJECT_REPORT.md)

## Capabilities

- Delayed and recurring jobs, priority aging and bounded worker concurrency
- Transactional outbox, fenced leases, automatic retries and dead-letter recovery
- DAG workflows with fan-out, fan-in, cancellation and configurable failure policies
- Ten built-in handlers, including data transforms, reports and controlled HTTPS GET
- Role-based access, audit events, authenticated live updates and operational metrics

## Architecture

```mermaid
flowchart LR
    Browser --> API
    API --> Postgres[(PostgreSQL)]
    Scheduler --> Postgres
    Delivery --> Postgres
    Delivery --> Redis[(Redis Streams)]
    Redis --> Workers[Worker replicas]
    Workers --> Postgres
    Recovery --> Postgres
    Prometheus --> API
    Prometheus --> Workers
    Grafana --> Prometheus
```

Admission commits a queued state and outbox record together. Workers claim a delivery revision, execute its handler and persist the result under a live lease and increasing fence. Delivery is at least once; external side effects need destination-side idempotency. See the [runtime diagrams](docs/architecture/ENGINE.md) for the full lifecycle and recovery paths.

## Verified results

The latest release verification records **58 passing automated tests**: 26 Java unit tests, 20 PostgreSQL/Redis integration tests, 4 frontend unit tests and 8 Playwright checks. A forced worker exit was recovered by another worker under a newer fence.

The historical single-host benchmark completed **10,000 synthetic jobs at 65.62 jobs/second with zero job failures using eight worker instances**. It used a 20 ms demo handler, four execution slots per worker and up to 12 concurrent submitters. The recorded throughput spans a bounded run on one Windows development host; it is not a multi-host capacity claim. See the [raw workload records](benchmarks/README.md) and [release readiness evidence](docs/RELEASE_READINESS.md).

## Quick start

Copy `.env.example` to `.env` and set independent random values for `DATABASE_PASSWORD`, `REDIS_PASSWORD` and `ADMIN_PASSWORD`. Then start the stack:

```sh
docker compose up --build -d --scale worker=2 --wait
docker compose ps
```

Sign in as `admin` using the password configured in `.env`. The console listens on [http://127.0.0.1:8080](http://127.0.0.1:8080). PostgreSQL, Redis and Actuator remain on the private Compose network. For Prometheus and the provisioned Grafana dashboard, set `GRAFANA_PASSWORD` and start the `monitoring` profile.

For a native Windows setup, install Java 21, Maven 3.9, Node.js 24 and isolated loopback PostgreSQL and Redis instances. Set `JAVA_HOME`, `DATABASE_URL`, `DATABASE_USER`, `DATABASE_PASSWORD`, `REDIS_PASSWORD` and `ADMIN_PASSWORD`, then build and launch:

```powershell
Set-Location backend
mvn -DskipTests package
Set-Location ..
./scripts/start-local.ps1 -RuntimeDirectory ./local-runtime -JdbcUrl $env:DATABASE_URL -Workers 2
Set-Location frontend
npm ci
npm run dev
```

## Verification

The release record documents dependency checks, browser coverage and boundaries. To run the primary checks locally:

```sh
cd backend
mvn clean verify
cd ../frontend
npm ci
npm run lint
npm run typecheck
npm test
npm run build
npm run test:e2e
```

The repository includes scripts for a live demo, worker failure injection and the synthetic benchmark. See [`benchmarks/README.md`](benchmarks/README.md) for workload parameters and interpretation.

## Security and limitations

The application uses BCrypt-backed sessions, role and ownership checks, CSRF protection, request limits and operator-configured HTTPS aliases. The latest recorded Maven and npm package scans reported no known advisories across the scanned dependency graphs; container image vulnerability scanning is not documented. A hosted deployment still needs TLS, secret management and network egress controls. Capacity snapshots are approximate, workflow payloads do not flow between nodes, and long-lived deployments would benefit from metrics rollups, cursor pagination, shared API sessions and explicit job-history retention. See the [security review](docs/SECURITY_REVIEW.md) and [architecture decisions](docs/adr/).

No project `LICENSE` file is currently included, so reuse terms are not explicitly declared. Development used AI assistance; the existing Git history preserves its original authorship and attribution.
