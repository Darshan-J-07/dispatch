import { useQuery } from '@tanstack/react-query'

export const states = ['SCHEDULED', 'QUEUED', 'RUNNING', 'RETRY_WAIT', 'SUCCEEDED', 'FAILED', 'CANCELLED', 'DEAD_LETTERED'] as const
export type JobState = typeof states[number]
export type User = { username: string; roles: string[] }
export type Page<T> = { items: T[]; page: number; size: number; hasMore: boolean }
export type Job = {
  id: string; name: string; handler: string; owner: string; state: JobState; priority: number;
  attempts: number; maxAttempts: number; createdAt: string; runAt: string | null;
  queuedAt: string | null; startedAt: string | null; finishedAt: string | null; expiresAt: string | null;
  workflowId: string | null; scheduleId: string | null;
}
export type JobDetail = { job: Job; payload: unknown; result: unknown; failure: string | null; timeoutMs: number }
export type Attempt = { number: number; fence: number; workerId: string; state: string; startedAt: string; finishedAt: string | null; failure: string | null }
export type JobEvent = { id: number; previousState: JobState | null; state: JobState; happenedAt: string; detail: string | null }
export type Worker = { id: string; host: string; status: string; concurrency: number; available: number; startedAt: string; heartbeatAt: string }
export type WorkerDetail = { worker: Worker; heartbeats: { minute: string; available: number }[] }
export type Workflow = { id: string; name: string; owner: string; state: string; policy: string; createdAt: string; finishedAt: string | null; completed: number; total: number }
export type WorkflowDetail = { workflow: Workflow; nodes: { key: string; jobId: string; name: string; state: JobState }[]; edges: { node: string; dependsOn: string }[] }
export type Schedule = { id: string; name: string; cron: string; enabled: boolean; nextAt: string; createdAt: string; job: { handler: string } }
export type Metrics = {
  total: number; states: Record<JobState, number>; retries: number; throughputLastMinute: number;
  activeWorkers: number; capacity: number; available: number; executionP95Ms: number | null;
  queueWaitAverageMs: number | null; history: { minute: string; succeeded: number; failed: number; retries: number }[];
}

export class ApiError extends Error {
  constructor(readonly status: number, message: string) { super(message) }
}

type Options = { method?: 'POST' | 'PATCH'; body?: object | URLSearchParams; key?: string; signal?: AbortSignal }
type CsrfToken = { token: string; header: string }
let csrf: Promise<CsrfToken> | undefined
export function clearCsrf() { csrf = undefined }

export async function api<T>(path: string, options: Options = {}): Promise<T> {
  const headers = new Headers({ Accept: 'application/json' })
  let body: BodyInit | undefined
  if (options.method) {
    const token = await (csrf ??= api<CsrfToken>('/auth/csrf').catch(error => {
      clearCsrf()
      throw error
    }))
    headers.set(token.header, token.token)
    if (options.key) headers.set('Idempotency-Key', options.key)
    if (options.body instanceof URLSearchParams) body = options.body
    else if (options.body) {
      headers.set('Content-Type', 'application/json')
      body = JSON.stringify(options.body)
    }
  }
  const response = await fetch('/api/v1' + path, { method: options.method, body, headers, signal: options.signal, credentials: 'same-origin' })
  if (!response.ok) {
    const problem = await response.json().catch(() => null)
    if (response.status === 401 || response.status === 403) clearCsrf()
    throw new ApiError(response.status, problem?.detail ?? 'The request could not be completed.')
  }
  if (response.status === 204) return undefined as T
  return response.json() as Promise<T>
}

export async function login(username: string, password: string) {
  await api('/auth/login', { method: 'POST', body: new URLSearchParams({ username, password }) })
  clearCsrf()
  return api<User>('/auth/me')
}

export function useRead<T>(path: string) {
  return useQuery({ queryKey: ['api', path], queryFn: ({ signal }) => api<T>(path, { signal }) })
}

export function writable(user: User) { return user.roles.some(role => role === 'ADMIN' || role === 'DEVELOPER') }
export const count = new Intl.NumberFormat('en')
const time = new Intl.DateTimeFormat('en-GB', { year: 'numeric', month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit', second: '2-digit', timeZone: 'UTC' })
const clock = new Intl.DateTimeFormat('en-GB', { hour: '2-digit', minute: '2-digit', timeZone: 'UTC' })
export function datetime(value: string | null) { return value ? time.format(new Date(value)) + ' UTC' : '—' }
export function shortTime(value: string) { return clock.format(new Date(value)) }
export function duration(value: number | null) {
  if (value === null) return '—'
  return value < 1000 ? `${Math.round(value)} ms` : `${(value / 1000).toFixed(2)} s`
}

export function message(error: unknown) { return error instanceof Error ? error.message : 'A request failed.' }
