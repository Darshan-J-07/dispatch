import type { ReactNode } from 'react'
import { AlertCircle, ArrowDown, ArrowLeft, ArrowRight, ChevronRight, Clock3, Inbox } from 'lucide-react'
import { Link } from 'react-router-dom'
import { datetime, message, type Job, type Page } from './api'

const labels: Record<string, string> = {
  SCHEDULED: 'Scheduled', QUEUED: 'Queued', RUNNING: 'Running', RETRY_WAIT: 'Retry wait',
  SUCCEEDED: 'Succeeded', FAILED: 'Failed', CANCELLED: 'Cancelled', DEAD_LETTERED: 'Dead-lettered',
  ACTIVE: 'Active', DRAINING: 'Draining', OFFLINE: 'Offline', TIMED_OUT: 'Timed out', LEASE_LOST: 'Lease lost',
}

export function Status({ state }: { state: string }) {
  return <span className={`status state-${state.toLowerCase()}`}><i />{labels[state] ?? state}</span>
}

export function Header({ title, detail, action, trail }: { title: string; detail?: string; action?: ReactNode; trail?: { to: string; text: string } }) {
  return <header className="page-header">
    <div>{trail && <Link to={trail.to} className="breadcrumb"><ArrowLeft size={14} />{trail.text}</Link>}<h1>{title}</h1>{detail && <p>{detail}</p>}</div>
    {action}
  </header>
}

export function Panel({ title, note, action, children }: { title: string; note?: string; action?: ReactNode; children: ReactNode }) {
  return <section className="panel"><div className="panel-heading"><div><h2>{title}</h2>{note && <p>{note}</p>}</div>{action}</div>{children}</section>
}

export function Pending() {
  return <div className="pending-state" role="status">
    <span>Loading…</span>
    <div className="pending-lines" aria-hidden="true"><span /><span /><span /></div>
  </div>
}

export function ErrorMessage({ error, retry }: { error: unknown; retry?: () => void }) {
  return <div role="alert" className="error"><AlertCircle size={17} /><span>{message(error)}</span>{retry && <button className="button compact" onClick={retry}>Try again</button>}</div>
}

export function Empty({ text = 'No records to show.', icon = 'inbox' }: { text?: string; icon?: 'inbox' | 'waiting' }) {
  return <div className="empty">{icon === 'inbox' ? <Inbox size={20} aria-hidden="true" /> : <Clock3 size={20} aria-hidden="true" />}{text}</div>
}

export function Pager<T>({ data, setPage }: { data: Page<T>; setPage: (page: number) => void }) {
  if (data.page === 0 && !data.hasMore) return null
  return <div className="pager"><span>Page {data.page + 1}</span>
    <button className="button icon-button" aria-label="Previous page" disabled={data.page === 0} onClick={() => setPage(data.page - 1)}><ArrowLeft size={16} /></button>
    <button className="button icon-button" aria-label="Next page" disabled={!data.hasMore} onClick={() => setPage(data.page + 1)}><ArrowRight size={16} /></button>
  </div>
}

export function JobsTable({ jobs, actions, compact = false, emptyText = 'No jobs match this view.' }: {
  jobs: Job[]; actions?: (job: Job) => ReactNode; compact?: boolean; emptyText?: string
}) {
  if (!jobs.length) return <Empty text={emptyText} />
  return <div className="table-scroll"><table>
    <thead><tr><th>Job</th><th>Status</th>{!compact && <><th>Priority</th><th>Attempts</th></>}<th>Submitted <ArrowDown size={12} /></th>{actions && <th>Actions</th>}<th aria-label="Details" /></tr></thead>
    <tbody>{jobs.map(job => <tr key={job.id}>
      <td><Link className="table-link" to={`/jobs/${job.id}`}>{job.name}</Link><small className="mono">{job.handler}</small></td>
      <td><Status state={job.state} /></td>
      {!compact && <><td><span className="priority">P{job.priority}</span></td><td className="mono">{job.attempts}</td></>}
      <td className="quiet nowrap">{datetime(job.createdAt)}</td>
      {actions && <td>{actions(job)}</td>}
      <td><Link className="table-arrow" to={`/jobs/${job.id}`} aria-label={`Open ${job.name}`}><ChevronRight size={16} /></Link></td>
    </tr>)}</tbody>
  </table></div>
}

export function Banner({ title, children }: { title: string; children: ReactNode }) {
  return <div className="banner"><AlertCircle size={18} /><div><strong>{title}</strong><p>{children}</p></div></div>
}
