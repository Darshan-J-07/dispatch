# Dispatch engineering history

This file summarizes implementation and verification milestones. Current release evidence and limitations are maintained in the [release readiness record](docs/RELEASE_READINESS.md).

| Milestone | Verified result |
| --- | --- |
| Durable execution | PostgreSQL job state and transactional outbox; Redis Streams transport; bounded Java workers with retries, leases and fencing. |
| Scheduling and workflows | Delayed and recurring jobs, priority aging, transactional DAG orchestration, fan-out and fan-in. |
| API and console | Authenticated REST and SSE, role and ownership checks, live React console, workflow graph and worker monitoring. |
| Native baseline | 24 Java unit, 10 integration, 4 frontend unit and 7 browser tests passed against native services. |
| Later release verification | 26 Java unit, 20 integration, 4 frontend unit and 8 Playwright tests passed: 58 in total. See [release evidence](docs/RELEASE_READINESS.md). |
| Failure recovery | Worker lease loss and recovery under a newer fence were observed, along with database and Redis recovery, timeout handling and capacity backpressure. |
| Synthetic benchmark | Nine workloads completed 16,600 jobs. The largest run completed 10,000 jobs using eight worker instances at 65.62 jobs/second with zero failures on one development host. See [benchmark details](benchmarks/README.md). |
| Publication | The repository is public on `main`; the later Spring upgrade and hosted verification are recorded in the [release readiness record](docs/RELEASE_READINESS.md). |
