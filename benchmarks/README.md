# Dispatch benchmark

The benchmark submits bounded batches through the authenticated REST API. Each job runs the built-in demo workload with a 20 ms delay and one allowed attempt by default. The default client has 12 concurrent submissions, and the runner validates the expected number of worker processes before beginning.

```sh
docker compose up -d --scale worker=2 --wait
node --env-file=.env benchmarks/run.mjs 100 2
```

Use 100, 1,000, 5,000 or 10,000 jobs with 1, 2, 4 or 8 workers. Configure `WRITE_RATE_LIMIT=30000` in the isolated API environment for large workloads and restart the API before the run. It defaults to 1,200 writes per minute. Raise `BENCHMARK_LIMIT_SECONDS` up to 900 for a larger run, and set `BENCHMARK_OUTPUT` to change the result directory. `DISPATCH_METRICS_URLS` accepts comma-separated loopback Actuator origins to record process CPU and JVM memory samples.

The runner records explicit run start and finish times, submission completion, poll request count, API acknowledgement, per-job database timestamps, final state, and optional resource samples. Initial monitoring preflight runs before the measurement starts. Jobs per second spans the first submission phase through the final successful or failed completion. Latency percentiles use nearest rank. The queue wait excludes time in SCHEDULED before admission. Resource samples are instantaneous JVM/process samples from Actuator and do not capture all host utilization.

The nine measured workloads finished 16,600 jobs in total. The largest used eight workers and completed 10,000 jobs in 152.40 seconds at 65.62 jobs/s. The report includes each run, including the slower four-worker repetition during system warm-up and concurrent verification activity.

[Raw result files](results/) · [Observed results and environment](../PROJECT_REPORT.md)
