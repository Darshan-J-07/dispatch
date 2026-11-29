import { execFileSync } from 'node:child_process'
import { randomUUID } from 'node:crypto'
import { compose, connect, until } from './client.mjs'

const scenario = process.argv[2]
if (!['scheduler', 'redis', 'postgres', 'duplicate', 'capacity', 'timeout'].includes(scenario)) {
  throw new Error('Choose scheduler, redis, postgres, duplicate, capacity, or timeout')
}
const existing = process.argv.includes('--existing')
const request = await connect()
const id = randomUUID()
const submit = (name, payload, options = {}) => request('/jobs', {
  method: 'POST', body: { name: `${name} ${id.slice(0, 7)}`, handler: 'demo', payload, ...options },
  key: options.key,
})
const read = id => request(`/jobs/${id}`)
const assert = (condition, reason) => { if (!condition) throw new Error(reason) }
let verified

if (scenario === 'duplicate') {
  const jobs = await Promise.all(Array.from({ length: 8 }, () => request('/jobs', {
    method: 'POST', key: id, body: { name: `Duplicate request ${id}`, handler: 'demo', payload: {} },
  })))
  assert(new Set(jobs.map(item => item.job.id)).size === 1, 'Duplicate requests created different jobs')
  verified = await until(() => read(jobs[0].job.id), value => value.job.state === 'SUCCEEDED')
} else if (scenario === 'timeout') {
  const job = await submit('Timeout probe', { delayMs: 3000 }, { timeoutMs: 150, maxAttempts: 1 })
  verified = await until(() => read(job.job.id), value => value.job.state === 'DEAD_LETTERED')
  const attempts = await request(`/jobs/${job.job.id}/attempts`)
  assert(attempts.items.length === 1 && attempts.items[0].state === 'TIMED_OUT', 'Expected one durable timeout')
} else if (scenario === 'capacity') {
  const workers = await request('/workers?size=100')
  const capacity = workers.items.filter(item => item.status === 'ACTIVE').reduce((sum, item) => sum + item.concurrency, 0)
  assert(capacity > 0 && capacity <= 40, 'Expected a small isolated worker pool')
  const jobs = await Promise.all(Array.from({ length: capacity + 5 }, (_, index) => submit(`Capacity probe ${index}`, { delayMs: 4500 })))
  await until(async () => Promise.all(jobs.map(item => read(item.job.id))), results => {
    const running = results.filter(item => item.job.state === 'RUNNING').length
    assert(running <= capacity, 'Active execution exceeded worker capacity')
    return running === capacity && results.some(item => item.job.state === 'SCHEDULED' || item.job.state === 'QUEUED')
  })
  verified = await Promise.all(jobs.map(item => until(() => read(item.job.id), value => value.job.state === 'SUCCEEDED')))
} else {
  if (existing) throw new Error('Service restart scenarios require the isolated Compose project')
  const job = await submit(`${scenario} restart probe`, { delayMs: 2000 }, { runAt: new Date(Date.now() + 2000).toISOString(), maxAttempts: 3 })
  await compose('restart', scenario)
  if (scenario === 'redis') {
    const output = execFileSync('docker', ['compose', 'exec', '-T', 'redis', 'sh', '-ec', 'REDISCLI_AUTH="$REDIS_PASSWORD" redis-cli PING'], { encoding: 'utf8' })
    assert(output.trim() === 'PONG', 'Redis did not reconnect')
  }
  verified = await until(() => read(job.job.id), value => value.job.state === 'SUCCEEDED', 90000)
}
console.log(JSON.stringify({ scenario, outcome: 'verified', jobs: Array.isArray(verified) ? verified.map(item => item.job.id) : [verified.job.id] }, null, 2))
