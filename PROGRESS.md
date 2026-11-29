# Dispatch progress

| Milestone | Result |
| --- | --- |
| Environment | Created an isolated Git repository and started Java 21, PostgreSQL 17.12 and Redis 8.2.10 on the native Windows host. Docker has no active engine. |
| Execution engine | Implemented job states, PostgreSQL outbox, Redis consumer-group delivery, bounded execution, worker fencing, retries, cooperative cancellation, timeouts and dead letters. |
| Scheduling and workflows | Implemented delayed jobs, priority aging, coordinated admission, UTC cron and transactional DAG orchestration. |
| API and security | Implemented scoped REST queries and mutations, BCrypt sessions, CSRF, ownership, roles, workload validation, rate limits, audit records and authenticated SSE. |
| Frontend | Implemented the live console, job history, workflow graph, schedule management, dead-letter queue, monitoring, and light and dark themes. |
| Operations | Added separated Compose roles, Grafana provisioning, Prometheus scraping, CI workflows and native Windows startup. Verified Compose syntax and pinned registry tags, and ran monitoring on native services. |
| Automated verification | Passed 24 Java unit, 10 real-service integration, 4 frontend unit and 7 production-build browser tests. Compiled both applications. |
| Failure verification | Observed live worker lease loss and recovery, scheduler restart, Redis and PostgreSQL downtime and reconnection, capacity backpressure, timeout and submission deduplication. |
| Performance | Recorded nine workloads across 1, 2, 4 and 8 workers, ranging from 100 to 10,000 jobs. All 16,600 benchmark jobs completed successfully. |
| Documentation | Added architecture diagrams, ADRs, genuine screenshots, interview guide, resume entry, reproducible commands and measured results. |
| Publication | Prepared the target remote, description and topics. Public creation and push await approval. |
