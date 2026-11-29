import { randomUUID } from 'node:crypto'
import { readFile } from 'node:fs/promises'
import { compose, connect, localUrl, terminal, until } from './client.mjs'

const existing = process.argv.includes('--existing')
const endpoint = localUrl(process.env.DISPATCH_URL)
if (!existing) await compose('up', '--build', '-d', '--scale', 'worker=2', '--wait')
const request = await until(() => connect(endpoint), Boolean, 90000, 3000)
const workers = await until(() => request('/workers?size=100'), found => found.items.filter(item => item.status === 'ACTIVE').length >= 2)
const label = randomUUID().slice(0, 8)
const submit = (name, delayMs, failFirst = 0, maxAttempts = 3) => request('/jobs', {
  method: 'POST', key: randomUUID(), body: { name: `${name} ${label}`, handler: 'demo',
    payload: { delayMs, failFirst }, maxAttempts, timeoutMs: 90000 },
})
async function detail(job) { return request('/jobs/' + job.job.id) }
const work = await Promise.all([
  submit('Batch checksum simulation', 100), submit('Batch report simulation', 150),
  submit('Transient failure', 150, 1), submit('Dead-letter demonstration', 100, 1, 1),
])
const flow = await request('/workflows', { method: 'POST', body: {
  name: `Demo fan-out and fan-in ${label}`, policy: 'REQUIRE_SUCCESS',
  nodes: [
    { key: 'root', job: { name: 'Prepare counts', handler: 'aggregate', payload: { values: [19, 31, 22] } } },
    { key: 'first', dependsOn: ['root'], job: { name: 'Count words', handler: 'word-frequency', payload: { text: 'dispatch local demo' } } },
    { key: 'second', dependsOn: ['root'], job: { name: 'Checksum', handler: 'sha256', payload: { text: 'dispatch-local-demo' } } },
    { key: 'join', dependsOn: ['first', 'second'], job: { name: 'Generate report', handler: 'report', payload: { title: 'Demo counts', values: [19, 31, 22] } } },
  ],
} })
const victims = await Promise.all(Array.from({ length: 8 }, (_, i) => submit(`Crash probe ${i + 1}`, 20000)))
const nativePids = process.env.DISPATCH_WORKER_PIDS ? JSON.parse(await readFile(process.env.DISPATCH_WORKER_PIDS, 'utf8')) : null
let victim
let expectedWorker
if (!existing || nativePids) {
  expectedWorker = existing ? Object.keys(nativePids)[0] : null
  let target
  if (!existing) {
    // Compose worker hostnames are their container IDs.
    const { execFileSync } = await import('node:child_process')
    target = execFileSync('docker', ['compose', 'ps', '-q', 'worker'], { encoding: 'utf8' }).trim().split(/\r?\n/)[0]
    expectedWorker = workers.items.find(worker => target.startsWith(worker.host))?.id
    if (!expectedWorker) throw new Error('Could not map the Compose container to a registered worker')
  }
  victim = await until(async () => {
    for (const candidate of victims) {
      const attempts = await request('/jobs/' + candidate.job.id + '/attempts')
      const attempt = attempts.items[0]
      if (attempt?.workerId === expectedWorker && attempt.state === 'RUNNING') return candidate
    }
  }, Boolean, 30000)
  if (existing) {
    const pid = Number(nativePids[expectedWorker])
    if (!Number.isSafeInteger(pid) || pid <= 0) throw new Error('Invalid disposable worker PID')
    process.kill(pid, 'SIGKILL')
  } else {
    const { execFileSync } = await import('node:child_process')
    execFileSync('docker', ['kill', target], { stdio: 'inherit' })
  }
}

const results = await Promise.all(work.map(job => until(() => detail(job), item => terminal.has(item.job.state))))
const pipeline = await until(() => request('/workflows/' + flow.workflow.id), result => result.workflow.state !== 'RUNNING')
if (results.slice(0, 3).some(item => item.job.state !== 'SUCCEEDED') || results[3].job.state !== 'DEAD_LETTERED' || pipeline.workflow.state !== 'SUCCEEDED') {
  throw new Error('The demo did not reach its expected durable state')
}
const retry = await request('/jobs/' + work[2].job.id + '/events')
if (!retry.items.some(item => item.state === 'RETRY_WAIT')) throw new Error('Automatic retry transition missing')
const dead = work[3].job.id
await request(`/dead-letter/${dead}/requeue`, { method: 'POST' })
await until(() => detail(work[3]), item => item.job.state === 'SUCCEEDED')
let recovery
if (victim) {
  await until(() => detail(victim), item => item.job.state === 'SUCCEEDED', 90000)
  const attempts = await request(`/jobs/${victim.job.id}/attempts`)
  if (!attempts.items.some(a => a.state === 'LEASE_LOST' && a.workerId === expectedWorker) ||
      !attempts.items.some(a => a.state === 'SUCCEEDED' && a.workerId !== expectedWorker)) {
    throw new Error('Expected a lost lease and successful recovery on a different worker')
  }
  recovery = { job: victim.job.id, attempts: attempts.items }
}
console.log(JSON.stringify({ label, jobs: results.map(value => ({ id: value.job.id, name: value.job.name, outcome: value.job.state })),
  workflow: pipeline.workflow, requeued: dead, recovery: recovery ?? 'Worker termination was not requested' }, null, 2))
