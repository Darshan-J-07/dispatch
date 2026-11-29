import { useMutation, useQueryClient } from '@tanstack/react-query'
import { Plus, RotateCcw, Search, X } from 'lucide-react'
import { useEffect, useRef, useState, type FormEvent } from 'react'
import { Link, useNavigate, useParams, useSearchParams } from 'react-router-dom'
import { api, datetime, duration, states, useRead, writable, type Attempt, type Job, type JobDetail, type JobEvent, type Page, type User } from './api'
import { Empty, ErrorMessage, Header, JobsTable, Pager, Panel, Pending, Status } from './ui'

export const examples: Record<string, object> = {
  demo: { delayMs: 1000, failFirst: 0 },
  'json-transform': { data: { name: 'Transit', value: 42 }, rename: { value: 'count' } },
  csv: { csv: 'route,passengers\nA,24\nB,36', column: 'passengers' },
  'word-frequency': { text: 'Dispatch schedules jobs. Workers execute jobs.' },
  sha256: { text: 'dispatch' }, primes: { limit: 100000 },
  aggregate: { values: [25, 17, 49, 32] },
  report: { title: 'Passenger count', values: [25, 17, 49, 32] },
  'image-resize': { base64: 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRFEAAAAASUVORK5CYII=', width: 24, height: 24 },
  'http-get': { target: 'example' },
}

function useNow() {
  const [now, setNow] = useState(Date.now)
  useEffect(() => {
    const timer = window.setInterval(() => setNow(Date.now()), 2000)
    return () => window.clearInterval(timer)
  }, [])
  return now
}

export function Jobs({ user, dead = false }: { user: User; dead?: boolean }) {
  const [params, setParams] = useSearchParams()
  const now = useNow()
  const value = (name: string, fallback = '') => params.get(name) ?? fallback
  function set(name: string, input: string) {
    const next = new URLSearchParams(params)
    if (input) next.set(name, input)
    else next.delete(name)
    if (name !== 'page') next.delete('page')
    setParams(next, { replace: true })
  }
  const page = Number(value('page', '0'))
  const filters = new URLSearchParams({ page: String(page), size: '20' })
  if (!dead) for (const name of ['state', 'search', 'sort']) if (value(name)) filters.set(name, value(name))
  const list = useRead<Page<Job>>((dead ? '/dead-letter' : '/jobs') + '?' + filters)
  const client = useQueryClient()
  const requeue = useMutation({ mutationFn: (id: string) => api(`/dead-letter/${id}/requeue`, { method: 'POST' }), onSuccess: () => client.invalidateQueries({ queryKey: ['api'] }) })
  return <>
    <Header title={dead ? 'Dead-letter queue' : 'Jobs'}
      detail={dead ? 'Inspect exhausted jobs and requeue eligible executions.' : 'Search jobs and inspect their execution history.'}
      action={!dead && writable(user) && <Link className="button primary" to="/jobs/new"><Plus size={16} /> Submit job</Link>} />
    {!!requeue.error && <ErrorMessage error={requeue.error} />}
    <section className="panel">
      {!dead && <div className="filter-bar">
        <label className="search"><Search size={16} /><input aria-label="Search job names" placeholder="Search job names" value={value('search')} onChange={e => set('search', e.target.value)} /></label>
        <select aria-label="Status filter" value={value('state')} onChange={e => set('state', e.target.value)}><option value="">All statuses</option>{states.map(state => <option key={state}>{state}</option>)}</select>
        <select aria-label="Sort jobs" value={value('sort', 'newest')} onChange={e => set('sort', e.target.value)}><option value="newest">Newest first</option><option value="oldest">Oldest first</option><option value="priority">Highest priority</option></select>
      </div>}
      {list.isPending ? <Pending /> : list.error ? <ErrorMessage error={list.error} retry={() => void list.refetch()} /> : <>
        <JobsTable jobs={list.data.items}
          emptyText={page > 0 ? 'No jobs on this page.' : dead ? 'The dead-letter queue is empty.' :
            value('search') || value('state') ? 'No jobs match this view.' : 'No jobs have been submitted yet.'}
          actions={dead && writable(user) ? job => job.workflowId ? '—' :
          <button className="button compact" disabled={requeue.isPending || Boolean(job.expiresAt && new Date(job.expiresAt).getTime() <= now)} onClick={() => requeue.mutate(job.id)}><RotateCcw size={14} /> Requeue</button> : undefined} />
        <Pager data={list.data} setPage={p => set('page', String(p))} />
      </>}
    </section>
  </>
}

export function SubmitJob() {
  const handlers = useRead<string[]>('/handlers')
  const [handler, setHandler] = useState('demo')
  const [payload, setPayload] = useState(JSON.stringify(examples.demo, null, 2))
  const [error, setError] = useState<unknown>()
  const last = useRef<{ body: string; key: string } | null>(null)
  const nav = useNavigate()
  const client = useQueryClient()
  const submit = useMutation({ mutationFn: ({ data, key }: { data: object; key: string }) => api<JobDetail>('/jobs', { method: 'POST', body: data, key }),
    onSuccess: detail => { void client.invalidateQueries({ queryKey: ['api'] }); nav(`/jobs/${detail.job.id}`) } })
  function onSubmit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault()
    setError(undefined)
    const form = new FormData(e.currentTarget)
    try {
      const date = (key: string) => form.get(key) ? new Date(String(form.get(key))).toISOString() : undefined
      const data = { name: form.get('name'), handler, payload: JSON.parse(payload), priority: Number(form.get('priority')),
        timeoutMs: Number(form.get('timeout')), maxAttempts: Number(form.get('attempts')), runAt: date('runAt'), expiresAt: date('expiresAt') }
      const body = JSON.stringify(data)
      if (last.current?.body !== body) last.current = { body, key: crypto.randomUUID() }
      submit.mutate({ data, key: last.current.key })
    } catch (e) { setError(e) }
  }
  return <>
    <Header title="Submit job" detail="Configure a handler, execution limits and an optional scheduled time." trail={{ to: '/jobs', text: 'Jobs' }} />
    <form className="panel form-card" onSubmit={onSubmit}>
      {(error || submit.error) ? <ErrorMessage error={error || submit.error} /> : null}
      {handlers.error && <ErrorMessage error={handlers.error} retry={() => void handlers.refetch()} />}
      <div className="form-grid"><label>Job name<input name="name" required maxLength={120} placeholder="Daily checksum" /></label>
        <label>Handler<select value={handler} onChange={e => { setHandler(e.target.value); setPayload(JSON.stringify(examples[e.target.value] ?? {}, null, 2)) }}>
          {(handlers.data ?? Object.keys(examples)).map(item => <option key={item}>{item}</option>)}</select></label>
      </div>
      <label>Payload <span className="field-note">JSON object</span><textarea spellCheck={false} rows={8} value={payload} onChange={e => setPayload(e.target.value)} required /></label>
      <div className="form-grid three"><label>Priority<select name="priority" defaultValue="2">{[4, 3, 2, 1, 0].map(p => <option key={p} value={p}>P{p}{p === 4 ? ' · Highest' : p === 0 ? ' · Lowest' : ''}</option>)}</select></label>
        <label>Timeout (ms)<input name="timeout" type="number" min={100} max={300000} defaultValue={30000} required /></label>
        <label>Maximum attempts<input name="attempts" type="number" min={1} max={10} defaultValue={3} required /></label></div>
      <div className="form-grid"><label>Run at <span className="field-note">Local time · optional</span><input name="runAt" type="datetime-local" /></label>
        <label>Expire at <span className="field-note">Local time · optional</span><input name="expiresAt" type="datetime-local" /></label></div>
      <div className="form-actions"><Link className="button" to="/jobs">Cancel</Link><button className="button primary" disabled={submit.isPending}><Plus size={16} />{submit.isPending ? 'Submitting…' : 'Submit job'}</button></div>
    </form>
  </>
}

export function JobDetails({ user }: { user: User }) {
  const { id } = useParams()
  const now = useNow()
  const [page, setPage] = useState(0)
  const [attemptPage, setAttemptPage] = useState(0)
  const job = useRead<JobDetail>(`/jobs/${id}`)
  const attempts = useRead<Page<Attempt>>(`/jobs/${id}/attempts?page=${attemptPage}`)
  const events = useRead<Page<JobEvent>>(`/jobs/${id}/events?page=${page}`)
  const client = useQueryClient()
  const command = useMutation({ mutationFn: (action: string) => api(`/jobs/${id}/${action}`, { method: 'POST' }), onSuccess: () => client.invalidateQueries({ queryKey: ['api'] }) })
  if (job.isPending) return <Pending />
  if (job.error) return <ErrorMessage error={job.error} retry={() => void job.refetch()} />
  const detail = job.data
  const item = detail.job
  const finished = item.finishedAt !== null
  const retryable = !item.workflowId && ['FAILED', 'DEAD_LETTERED'].includes(item.state) && (!item.expiresAt || new Date(item.expiresAt).getTime() > now)
  const elapsed = item.finishedAt && item.startedAt ? new Date(item.finishedAt).getTime() - new Date(item.startedAt).getTime() : null
  return <>
    <Header title={item.name} detail={item.id} trail={{ to: '/jobs', text: 'Jobs' }} action={writable(user) &&
      (!finished ? <button className="button danger" disabled={command.isPending} onClick={() => command.mutate('cancel')}><X size={16} /> Cancel job</button> :
        retryable && <button className="button primary" disabled={command.isPending} onClick={() => command.mutate('retry')}><RotateCcw size={16} /> Retry job</button>)} />
    {!!command.error && <ErrorMessage error={command.error} />}
    <Panel title="Execution details" action={<Status state={item.state} />}>
      <dl className="details-grid"><div><dt>Handler</dt><dd className="mono">{item.handler}</dd></div><div><dt>Priority</dt><dd>P{item.priority}</dd></div>
        <div><dt>Attempts</dt><dd>{item.attempts}</dd></div><div><dt>Timeout</dt><dd>{duration(detail.timeoutMs)}</dd></div>
        <div><dt>Submitted</dt><dd>{datetime(item.createdAt)}</dd></div><div><dt>Started</dt><dd>{datetime(item.startedAt)}</dd></div>
        <div><dt>Finished</dt><dd>{datetime(item.finishedAt)}</dd></div><div><dt>Last execution</dt><dd>{duration(elapsed)}</dd></div>
        {item.workflowId && <div><dt>Workflow</dt><dd><Link to={`/workflows/${item.workflowId}`}>Open workflow</Link></dd></div>}
        {detail.failure && <div className="failure-detail"><dt>Failure reason</dt><dd>{detail.failure}</dd></div>}
      </dl>
    </Panel>
    <div className="split"><Panel title="Payload"><pre>{JSON.stringify(detail.payload, null, 2)}</pre></Panel>
      <Panel title="Result">{detail.result === null ? <Empty text="No result recorded." /> : <pre>{JSON.stringify(detail.result, null, 2)}</pre>}</Panel></div>
    <Panel title="Execution attempts">
      {attempts.isPending ? <Pending /> : attempts.error ? <ErrorMessage error={attempts.error} /> : <>
        {attempts.data.items.length ? <div className="table-scroll"><table><thead><tr><th>Attempt / fence</th><th>Status</th><th>Worker</th><th>Started</th><th>Finished / failure</th></tr></thead>
          <tbody>{attempts.data.items.map(a => <tr key={a.number}><td className="mono">#{a.number} / {a.fence}</td><td><Status state={a.state} /></td>
            <td><Link className="mono" to={`/workers/${a.workerId}`}>{a.workerId.slice(0, 8)}</Link></td><td className="nowrap">{datetime(a.startedAt)}</td><td className="nowrap">{datetime(a.finishedAt)}{a.failure && <small>{a.failure}</small>}</td></tr>)}</tbody>
        </table></div> : <Empty text="Waiting for the first execution attempt." icon="waiting" />}
        <Pager data={attempts.data} setPage={setAttemptPage} />
      </>}
    </Panel>
    <Panel title="State history">
      {events.isPending ? <Pending /> : events.error ? <ErrorMessage error={events.error} /> : <>
        <ol className="timeline">{events.data.items.map(event => <li key={event.id}><Status state={event.state} /><span>{event.detail ?? 'State updated'}</span><time>{datetime(event.happenedAt)}</time></li>)}</ol>
        <Pager data={events.data} setPage={setPage} />
      </>}
    </Panel>
  </>
}
