import { Activity, ArrowUpRight, CheckCircle2, Clock3, Database, ListTodo, Plus, Server } from 'lucide-react'
import { Area, AreaChart, CartesianGrid, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import { Link } from 'react-router-dom'
import { count, duration, shortTime, useRead, writable, type Job, type Metrics, type Page, type User } from './api'
import { Empty, ErrorMessage, Header, JobsTable, Panel, Pending, Status } from './ui'

export function Overview({ user, monitoring = false }: { user: User; monitoring?: boolean }) {
  const metrics = useRead<Metrics>('/metrics/summary')
  const jobs = useRead<Page<Job>>('/jobs?size=8')
  return <>
    <Header title={monitoring ? 'Monitoring' : 'Overview'}
      detail={monitoring ? 'Throughput, latency and capacity from live execution records.' : 'Track executions, queue health and worker capacity.'}
      action={!monitoring && writable(user) && <Link className="button primary" to="/jobs/new"><Plus size={17} /> Submit job</Link>} />
    {metrics.isPending ? <Pending /> : metrics.error ? <ErrorMessage error={metrics.error} retry={() => void metrics.refetch()} /> :
      <DashboardMetrics metrics={metrics.data} monitoring={monitoring} />}
    {!monitoring && <Panel title="Recent jobs" action={<Link className="button compact" to="/jobs">View jobs <ArrowUpRight size={14} /></Link>}>
      {jobs.isPending ? <Pending /> : jobs.error ? <ErrorMessage error={jobs.error} retry={() => void jobs.refetch()} /> : <JobsTable jobs={jobs.data.items} compact />}
    </Panel>}
  </>
}

function DashboardMetrics({ metrics, monitoring }: { metrics: Metrics; monitoring: boolean }) {
  const terminal = metrics.states.SUCCEEDED + metrics.states.FAILED + metrics.states.DEAD_LETTERED
  const rate = terminal === 0 ? '—' : `${(100 * metrics.states.SUCCEEDED / terminal).toFixed(1)}%`
  const stats = monitoring ? [
    { label: 'Execution p95', value: duration(metrics.executionP95Ms), caption: 'Finished attempts · 24h', Icon: Activity },
    { label: 'Queue wait', value: duration(metrics.queueWaitAverageMs), caption: 'Average · 24h', Icon: Clock3 },
    { label: 'Throughput', value: count.format(metrics.throughputLastMinute), caption: 'Jobs finished · 1m', Icon: Database },
    { label: 'Worker slots', value: `${metrics.capacity - metrics.available} / ${metrics.capacity}`, caption: 'Occupied / available capacity', Icon: Server },
    { label: 'Success rate', value: rate, caption: 'All completed outcomes', Icon: CheckCircle2 },
  ] : [
    { label: 'Total jobs', value: count.format(metrics.total), caption: 'All submitted jobs', Icon: Database },
    { label: 'Queued', value: count.format(metrics.states.QUEUED), caption: `${metrics.states.SCHEDULED} scheduled`, Icon: ListTodo },
    { label: 'Running', value: count.format(metrics.states.RUNNING), caption: `${metrics.capacity} worker slots`, Icon: Activity },
    { label: 'Success rate', value: rate, caption: `${metrics.states.SUCCEEDED} succeeded`, Icon: CheckCircle2 },
    { label: 'Active workers', value: count.format(metrics.activeWorkers), caption: `${metrics.available} slots free`, Icon: Server },
  ]
  const shown = ['SUCCEEDED', 'RUNNING', 'QUEUED', 'SCHEDULED', 'RETRY_WAIT', 'FAILED', 'DEAD_LETTERED', 'CANCELLED'] as const
  return <>
    <section className="stat-grid" aria-label="Execution metrics">
      {stats.map(({ label, value, caption, Icon }) => <div className="stat" key={label}><div className="stat-label"><span>{label}</span><Icon size={16} /></div><strong>{value}</strong><small>{caption}</small></div>)}
    </section>
    <div className="overview-grid">
      <Panel title="Execution activity" note="Terminal outcomes and retry transitions per minute" action={<span className="period">Last 30 min · UTC</span>}>
        {metrics.history.length ? <div className="chart" role="img" aria-label="Execution activity over the last thirty minutes">
          <ResponsiveContainer width="100%" height="100%" minWidth={0}>
            <AreaChart data={metrics.history} margin={{ left: 0, right: 13, top: 14, bottom: 5 }}>
              <CartesianGrid vertical={false} stroke="var(--border)" strokeDasharray="3 4" />
              <XAxis dataKey="minute" tickFormatter={shortTime} tickLine={false} axisLine={false} minTickGap={31} tick={{ fill: 'var(--muted)', fontSize: 11 }} />
              <YAxis width={35} allowDecimals={false} domain={[0, 'auto']} tickLine={false} axisLine={false} tick={{ fill: 'var(--muted)', fontSize: 11 }} />
              <Tooltip labelFormatter={x => shortTime(String(x)) + ' UTC'} contentStyle={{ background: 'var(--panel)', borderColor: 'var(--border)', borderRadius: 5 }} />
              <Area type="monotone" dataKey="succeeded" name="Succeeded" stroke="var(--accent)" fill="var(--accent)" fillOpacity={0.13} strokeWidth={2} isAnimationActive={false} />
              <Area type="monotone" dataKey="failed" name="Failed" stroke="var(--red)" fill="var(--red)" fillOpacity={0.1} strokeWidth={2} isAnimationActive={false} />
              <Area type="monotone" dataKey="retries" name="Retries" stroke="var(--amber)" fill="var(--amber)" fillOpacity={0.05} strokeWidth={1.5} isAnimationActive={false} />
            </AreaChart>
          </ResponsiveContainer>
        </div> : <Empty text="No execution metrics yet." />}
        <div className="chart-legend"><span><i className="dot blue" />Succeeded</span><span><i className="dot red" />Failed</span><span><i className="dot amber" />Retries</span></div>
      </Panel>
      <Panel title="Job states" note="Current state across submitted jobs">
        <div className="distribution" aria-hidden="true">{shown.map(state => metrics.states[state] > 0 &&
          <div key={state} className={`segment state-${state.toLowerCase()}`} style={{ flexGrow: metrics.states[state] }} />)}</div>
        <dl className="state-list">{shown.map(state => <div key={state}><dt><Status state={state} /></dt><dd>{count.format(metrics.states[state])}</dd></div>)}</dl>
      </Panel>
    </div>
    {monitoring && <Panel title="Operational counters"><dl className="details-grid compact-details">
      <div><dt>Retries</dt><dd>{metrics.retries}</dd></div><div><dt>Failed jobs</dt><dd>{metrics.states.FAILED}</dd></div>
      <div><dt>Dead-lettered</dt><dd>{metrics.states.DEAD_LETTERED}</dd></div><div><dt>Queue depth</dt><dd>{metrics.states.QUEUED}</dd></div>
      <div><dt>Active workers</dt><dd>{metrics.activeWorkers}</dd></div><div><dt>Failure rate</dt><dd>{terminal ? `${(100 * (metrics.states.FAILED + metrics.states.DEAD_LETTERED) / terminal).toFixed(1)}%` : '—'}</dd></div>
    </dl></Panel>}
  </>
}
