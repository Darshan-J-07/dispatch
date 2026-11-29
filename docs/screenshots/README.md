# Dispatch screenshots

Captured from the approved console against the running local API, PostgreSQL, Redis and Java workers. Timestamps, worker registrations, chart values, attempt histories and job states are actual fixture-run data. Set `DISPATCH_SCREENSHOTS` to an output directory and run the browser suite to capture another fixture run.

| Screen | Image |
| --- | --- |
| Sign-in screen before credentials are entered | [Sign in](sign-in.png) |
| Overview and live execution activity | [Dark overview](overview.png) · [Light overview](overview-light.png) |
| Job submission | [Submission](job-submission.png) |
| Running execution | [Running job](job-running.png) |
| Successful execution and attempt history | [Job history](job-execution-history.png) |
| Transient failure, automatic retry and later success | [Retry history](automatic-retry.png) |
| Dead-letter queue and requeue control | [Dead letters](dead-letter-queue.png) |
| Multiple active workers | [Workers](workers.png) |
| Fan-out and fan-in workflow | [Workflow](workflow-dag.png) |
| Application monitoring | [Monitoring](monitoring.png) |
| Grafana with live Prometheus data | [Grafana dashboard](grafana-dispatch-engine.png) |
| Responsive overview at 390 pixels | [Mobile](mobile-overview.png) |
