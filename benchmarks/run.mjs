import { randomUUID } from 'node:crypto'
import { mkdir, writeFile } from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import { setTimeout as delay } from 'node:timers/promises'
import { connect, localUrl, terminal, until } from '../scripts/client.mjs'

const number = Number(process.argv[2] ?? 100)
const expectedWorkers = Number(process.argv[3] ?? 1)
const limitSeconds = Number(process.env.BENCHMARK_LIMIT_SECONDS ?? 300)
const workloadDelay = Number(process.env.BENCHMARK_JOB_MS ?? 20)
const submissionConcurrency = Number(process.env.BENCHMARK_CLIENTS ?? 12)
if (![100, 1000, 5000, 10000].includes(number) || ![1, 2, 4, 8].includes(expectedWorkers) ||
    !Number.isInteger(limitSeconds) || limitSeconds < 10 || limitSeconds > 900 ||
    !Number.isInteger(workloadDelay) || workloadDelay < 0 || workloadDelay > 1000 ||
    !Number.isInteger(submissionConcurrency) || submissionConcurrency < 1 || submissionConcurrency > 32) {
  throw new Error('Invalid jobs, worker count, or benchmark limits')
}

const url = localUrl(process.env.DISPATCH_URL)
const request = await connect(url)
const prefix = `bench-${randomUUID().slice(0, 8)}-`
const workerRows = await request('/workers?size=100')
const workers = workerRows.items.filter(item => item.status === 'ACTIVE')
if (workers.length !== expectedWorkers) throw new Error(`Expected ${expectedWorkers} active workers, found ${workers.length}`)
const metricUrls = (process.env.DISPATCH_METRICS_URLS ?? '').split(',').filter(Boolean).map(localUrl)
const samples = []
const raw = []
let lastSample = 0
async function sample() {
  if (!metricUrls.length || Date.now() - lastSample < 2000) return
  lastSample = Date.now()
  const readings = await Promise.all(metricUrls.map(async origin => {
    try {
      const response = await fetch(origin + '/actuator/prometheus', { signal: AbortSignal.timeout(1500) })
      if (!response.ok) throw new Error(String(response.status))
      const lines = (await response.text()).split('\n')
      const values = pattern => lines.filter(line => pattern.test(line)).map(line => Number(line.split(' ').at(-1))).filter(Number.isFinite)
      return { origin, processCpu: values(/^process_cpu_usage /)[0] ?? null, jvmBytes: values(/^jvm_memory_used_bytes[ {]/).reduce((a, b) => a + b, 0) }
    } catch (error) { return { origin, error: error.message } }
  }))
  samples.push({ timestamp: new Date().toISOString(), readings })
}
await sample()
const started = Date.now()
const deadline = started + limitSeconds * 1000
let index = 0
const outcomes = await Promise.allSettled(Array.from({ length: submissionConcurrency }, async () => {
  while (index < number && Date.now() < deadline) {
    const id = index++
    const submittedAt = Date.now()
    try {
      const response = await request('/jobs', { method: 'POST', key: prefix + id, body: {
        name: prefix + String(id).padStart(5, '0'), handler: 'demo', payload: { delayMs: workloadDelay }, maxAttempts: 1,
      } })
      raw.push({ id: response.job.id, submittedAt, acceptedAt: Date.now(), createdAt: response.job.createdAt })
    } catch (error) { raw.push({ number: id, submittedAt, error: error.message }) }
  }
}))
if (outcomes.some(outcome => outcome.status === 'rejected')) throw new Error('Benchmark submission pool failed')
const submissionEndedAt = Date.now()
const accepted = raw.filter(item => item.id)
const acceptedIds = new Set(accepted.map(item => item.id))
if (acceptedIds.size !== accepted.length) throw new Error('Benchmark received duplicate job IDs')
const complete = new Map()
let pollRequests = 0
async function collect() {
  for (let page = 0; Date.now() < deadline; page++) {
    pollRequests++
    const found = await request(`/jobs?size=100&search=${prefix}&page=${page}`)
    for (const job of found.items) if (acceptedIds.has(job.id) && terminal.has(job.state)) complete.set(job.id, job)
    if (!found.hasMore) break
  }
}
if (accepted.length) await until(async () => { await collect(); await sample(); return complete.size }, n => n === accepted.length,
  Math.max(1, deadline - Date.now()), 500).catch(() => {})
if (Date.now() < deadline) await delay(20)
await sample()
for (const item of accepted) {
  const job = complete.get(item.id)
  if (!job) continue
  item.state = job.state
  item.queuedAt = job.queuedAt
  item.startedAt = job.startedAt
  item.finishedAt = job.finishedAt
  item.latencyMs = Date.parse(job.finishedAt) - item.submittedAt
  item.queueWaitMs = job.startedAt && job.queuedAt ? Date.parse(job.startedAt) - Date.parse(job.queuedAt) : null
}
const finished = raw.filter(item => item.state)
const samplesFor = key => finished.map(item => item[key]).filter(Number.isFinite).sort((a, b) => a - b)
const percentile = (values, p) => values.length ? values[Math.ceil(values.length * p) - 1] : null
const latency = samplesFor('latencyMs')
const actualEnd = finished.length ? Math.max(...finished.map(item => Date.parse(item.finishedAt))) : Date.now()
const elapsed = Math.max(1, actualEnd - started)
const summary = {
  recordedAt: new Date().toISOString(), requested: number, accepted: accepted.length, terminal: finished.length,
  failed: finished.filter(item => item.state !== 'SUCCEEDED').length, submissionErrors: raw.filter(item => item.error).length,
  startedAt: started, submissionEndedAt, finishedAt: actualEnd, pollRequests,
  elapsedMs: elapsed, jobsPerSecond: Number((1000 * finished.length / elapsed).toFixed(2)),
  p50Ms: percentile(latency, 0.50), p95Ms: percentile(latency, 0.95), p99Ms: percentile(latency, 0.99),
  queueWaitP95Ms: percentile(samplesFor('queueWaitMs'), 0.95),
  failureRate: finished.length ? finished.filter(item => item.state !== 'SUCCEEDED').length / finished.length : null,
  workers: workers.map(({ id, concurrency }) => ({ id, concurrency })),
  workloadDelayMs: workloadDelay, submissionConcurrency, elapsedLimitSeconds: limitSeconds,
  hardware: { cpu: os.cpus()[0]?.model, logicalCores: os.cpus().length, memoryBytes: os.totalmem(), platform: os.platform(), release: os.release(), node: process.version },
}
const directory = process.env.BENCHMARK_OUTPUT ?? 'benchmarks/results'
await mkdir(directory, { recursive: true })
const file = path.join(directory, `${summary.recordedAt.replace(/[:.]/g, '-')}-${number}-jobs-${expectedWorkers}-workers.json`)
await writeFile(file, JSON.stringify({ summary, raw, resourceSamples: samples }, null, 2) + '\n')
console.log(JSON.stringify({ file, ...summary }, null, 2))
if (accepted.length !== number || finished.length !== number || summary.failed) process.exitCode = 1
