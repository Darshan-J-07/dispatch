# Dispatch

Dispatch moves scheduled and long-running work out of request threads. PostgreSQL owns job state, Redis Streams delivers work, and independently running Java workers execute registered handlers. The React console shows live jobs, histories, workflow graphs, worker health and throughput.

![Dispatch console with verified local jobs](docs/screenshots/overview.png)

[Screen gallery](docs/screenshots/) · [Local setup](#quick-start) · [Architecture](docs/architecture/ENGINE.md) · [Engineering guide](docs/ENGINEERING_GUIDE.md) · [Project report](PROJECT_REPORT.md)

- Priority aging, delayed and recurring runs, and bounded worker concurrency
- Transactional outbox, fenced leases, automatic retries and dead-letter requeue
- DAG workflows with fan-out, fan-in, cancellation and two failure policies
- Ten built-in workload types, including data transforms, reports and controlled HTTPS GET
- Role-based access, audit events, live updates and operational metrics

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

Submission persists a job and its idempotency key. The scheduler commits queue admission and an outbox row together. Workers claim the current delivery revision, execute the handler, and persist an outcome under a live lease and increasing fence. Recovery records expired attempts and schedules another try or dead-letters the job. [Lifecycle, delivery, outbox, DAG and recovery diagrams](docs/architecture/ENGINE.md)

The delivery model is **at least once**. A stale result cannot change the durable job. Handlers with external effects would need a cooperating destination and a stable operation key to deduplicate those effects. Cancellation changes database state and cooperatively interrupts running work.

## Stack

Java 21, Spring Boot 4.1.3, Spring Framework 7.0.11, Spring Security, Spring Data JPA, Spring Data Redis, JDBC, Flyway, PostgreSQL, Redis Streams, React 19, TypeScript, Vite, Tailwind CSS, TanStack Query, Recharts, Actuator, Micrometer, Prometheus, Grafana, Docker Compose and GitHub Actions.

## Quick start

Copy `.env.example` to `.env`. Set independent random values for `DATABASE_PASSWORD`, `REDIS_PASSWORD` and `ADMIN_PASSWORD`. Set the optional `DEVELOPER_PASSWORD` and `VIEWER_PASSWORD` to bootstrap those accounts. Account passwords require 14 or more characters and at most 72 UTF-8 bytes.

```sh
docker compose config --quiet
docker compose up --build -d --scale worker=2 --wait
docker compose ps
```

Sign in as `admin` using the password you supplied. PostgreSQL, Redis and Actuator stay on the private Compose network. The frontend listens on loopback. [Dispatch console](http://127.0.0.1:8080/)

Set a separate `GRAFANA_PASSWORD` and run `docker compose --profile monitoring up -d` for Prometheus and the provisioned dashboard. Grafana uses username `admin`. Use `docker compose down` to stop the stack while retaining its data. Bootstrap credentials create new accounts. Changing an environment value leaves the password for an existing account in the retained database unchanged. [Grafana](http://127.0.0.1:3000/)

### Windows without Docker

Use existing isolated PostgreSQL 17 and Redis 7 or 8 instances on loopback. Create a database and provide a user that can apply Flyway migrations. Install Java 21, Maven 3.9 and Node.js 24. Set `JAVA_HOME`, `DATABASE_URL`, `DATABASE_USER`, `DATABASE_PASSWORD`, `REDIS_PASSWORD` and `ADMIN_PASSWORD` as appropriate. The native launcher serves HTTP on loopback and saves worker process IDs and logs to its runtime directory.

```powershell
Set-Location backend
mvn -DskipTests package
Set-Location ..
./scripts/start-local.ps1 -RuntimeDirectory ./local-runtime -JdbcUrl $env:DATABASE_URL -Workers 2
Set-Location frontend
npm ci
npm run dev
```

The dev frontend proxies to the API on port 8080. Set `DISPATCH_API_URL` for a custom API port. On Linux and macOS start the same JAR with `api,scheduler,delivery,recovery`, then start each worker JAR with the `worker` profile, a distinct Actuator port and `--server.port=-1`. The Compose layout runs each role independently. Sign in before opening the docs. [OpenAPI JSON](http://127.0.0.1:8080/v3/api-docs) · [Swagger UI](http://127.0.0.1:8080/swagger-ui/index.html)

## API and workloads

The browser uses an authenticated cookie and submits a CSRF header on writes. The script client handles both. Set `ADMIN_PASSWORD` in your shell before running an example from the repository root.

```js
import { connect } from './scripts/client.mjs'

const request = await connect()
const result = await request('/jobs', {
  method: 'POST', key: 'word-count-example-1',
  body: {
    name: 'Count sample words', handler: 'word-frequency',
    payload: { text: 'Dispatch schedules jobs. Workers execute jobs.' },
    priority: 3, timeoutMs: 3000, maxAttempts: 3,
  },
})
console.log(await request('/jobs/' + result.job.id + '/events'))
```

Set a future UTC `runAt` for a delayed job. A schedule request uses six-field UTC cron, for example `{"name":"Refresh","cron":"0 */15 * * * *","job":{"name":"Refresh","handler":"sha256","payload":{"text":"example"}}}` with `POST /api/v1/schedules`. The job form provides sample payloads for each handler.

Submit a workflow to `POST /api/v1/workflows`.

```json
{
  "name": "Analysis pipeline",
  "policy": "REQUIRE_SUCCESS",
  "nodes": [
    {"key":"prepare","job":{"name":"Prepare","handler":"aggregate","payload":{"values":[1,2,3]}}},
    {"key":"checksum","dependsOn":["prepare"],"job":{"name":"Checksum","handler":"sha256","payload":{"text":"fixture"}}},
    {"key":"report","dependsOn":["prepare"],"job":{"name":"Report","handler":"report","payload":{"title":"Rollup","values":[1,2,3]}}},
    {"key":"finish","dependsOn":["checksum","report"],"job":{"name":"Finish","handler":"demo","payload":{}}}
  ]
}
```

## Verification and demo

See the [release readiness record](docs/RELEASE_READINESS.md) for the upgraded build and dependency checks. The [pre-release audit](PRE_RELEASE_AUDIT.md) records the baseline regressions and independent review of the original benchmark.

The release verification covers 26 Java unit tests, 20 integrations with PostgreSQL and Redis, 4 frontend unit tests and 8 browser tests. The UI release reran lint, type-checking, the production build and both frontend suites against the live local stack. [GitHub Actions runs](https://github.com/Darshan-J-07/dispatch/actions/workflows/verify.yml)

A forced worker exit recovered on a different worker. The historical eight-worker run completed 10,000 synthetic jobs at 65.62 jobs per second with zero failures on one development host. [Raw benchmark results](benchmarks/README.md) · [Project report](PROJECT_REPORT.md)

```sh
cd backend
mvn clean verify
cd ../frontend
npm ci
npm run lint
npm run typecheck
npm test
npm run build
npx playwright install chromium
npm run test:e2e
```

Integration tests use Testcontainers by default. To use isolated native services, set `DISPATCH_IT_JDBC`, `DISPATCH_IT_DB_USER`, `DISPATCH_IT_DB_PASSWORD`, `DISPATCH_IT_REDIS_HOST`, `DISPATCH_IT_REDIS_PORT` and `DISPATCH_IT_REDIS_PASSWORD` as needed. The suite creates its own temporary schema and uses dedicated Redis logical database 11. Browser tests require `ADMIN_PASSWORD`, `VIEWER_PASSWORD`, `DISPATCH_E2E_URL` and an active two-worker stack.

```sh
node --env-file=.env scripts/demo.mjs
node --env-file=.env scripts/failure-injection.mjs duplicate
node --env-file=.env scripts/failure-injection.mjs timeout
node --env-file=.env benchmarks/run.mjs 100 2
```

The demo launches two Compose workers, exercises a crash, and shows actual retries, a dead-letter requeue and workflow results. For a running local stack, pass `--existing`. A native crash demo requires `DISPATCH_WORKER_PIDS` pointing to a JSON object mapping worker UUIDs to disposable process IDs. [Benchmark workload and verified measurements](benchmarks/README.md) · [Test results and verification boundaries](PROJECT_REPORT.md)

## Security and limitations

BCrypt-backed sessions have a 30-minute idle limit and an eight-hour absolute limit. Spring Security applies roles, ownership, and session-bound CSRF after login. The pre-login CSRF cookie avoids allocating HTTP sessions for anonymous token requests. Live streams are limited to four per session and close on the next send after session invalidation. Roles cover Administrator, Developer and Viewer. The HTTP handler accepts only an admin-configured alias, bounds network access, blocks redirects and returns response metadata and a checksum. A deployment beyond loopback needs TLS, external secret management and appropriate network egress controls.

Worker capacity snapshots are approximate and distributed execution has no global start or completion order. Workflow payloads remain independent. Metrics use SQL aggregates and retained job history. Long-lived deployment would benefit from rollups, cursor pagination, shared API sessions and explicit retention for job history. [Architecture decisions](docs/adr/)

## Screenshots and study materials

[Application screenshots](docs/screenshots/) · [Engineering guide](docs/ENGINEERING_GUIDE.md) · [Resume and LaTeX entry](docs/RESUME.md) · [Progress](PROGRESS.md)
