import { useMutation, useQueryClient } from '@tanstack/react-query'
import { CalendarClock, Pencil, Plus } from 'lucide-react'
import { useState, type FormEvent } from 'react'
import { Link, useParams } from 'react-router-dom'
import { api, datetime, useRead, writable, type Page, type Schedule, type User, type Worker, type WorkerDetail } from './api'
import { examples } from './jobs'
import { Empty, ErrorMessage, Header, Pager, Panel, Pending, Status } from './ui'

export function Workers() {
  const [page, setPage] = useState(0)
  const workers = useRead<Page<Worker>>(`/workers?page=${page}`)
  return <>
    <Header title="Workers" detail="Inspect registered workers, available slots and recent heartbeats." />
    <section className="panel">
      {workers.isPending ? <Pending /> : workers.error ? <ErrorMessage error={workers.error} retry={() => void workers.refetch()} /> : <>
        {workers.data.items.length ? <div className="table-scroll"><table><thead><tr><th>Worker</th><th>Health</th><th>Capacity</th><th>Last heartbeat</th></tr></thead>
          <tbody>{workers.data.items.map(worker => <tr key={worker.id}><td><Link className="table-link" to={`/workers/${worker.id}`}>{worker.host}</Link>
            <small className="mono">{worker.id}</small></td><td><Status state={worker.status} /></td>
            <td><div className="progress-line"><progress value={worker.available} max={worker.concurrency} /><span>{worker.available}/{worker.concurrency} free</span></div></td>
            <td className="quiet nowrap">{datetime(worker.heartbeatAt)}</td></tr>)}</tbody>
        </table></div> : <Empty text="No worker has checked in." />}
        <Pager data={workers.data} setPage={setPage} />
      </>}
    </section>
  </>
}

export function WorkerDetails() {
  const { id } = useParams()
  const query = useRead<WorkerDetail>(`/workers/${id}`)
  if (query.isPending) return <Pending />
  if (query.error) return <ErrorMessage error={query.error} />
  const { worker, heartbeats } = query.data
  return <>
    <Header title={worker.host} detail={worker.id} trail={{ to: '/workers', text: 'Workers' }} />
    <Panel title="Worker status" action={<Status state={worker.status} />}><dl className="details-grid">
      <div><dt>Concurrency</dt><dd>{worker.concurrency} slots</dd></div><div><dt>Available</dt><dd>{worker.available} slots</dd></div>
      <div><dt>Registered</dt><dd>{datetime(worker.startedAt)}</dd></div><div><dt>Last heartbeat</dt><dd>{datetime(worker.heartbeatAt)}</dd></div>
    </dl></Panel>
    <Panel title="Recent heartbeats" note="One capacity sample per minute">
      {heartbeats.length ? <div className="table-scroll"><table><thead><tr><th>UTC minute</th><th>Available slots</th></tr></thead>
        <tbody>{heartbeats.map(value => <tr key={value.minute}><td>{datetime(value.minute)}</td><td>{value.available}</td></tr>)}</tbody>
      </table></div> : <Empty />}
    </Panel>
  </>
}

export function Schedules({ user }: { user: User }) {
  const [page, setPage] = useState(0)
  const [create, showCreate] = useState(false)
  const [edit, setEdit] = useState<string>()
  const list = useRead<Page<Schedule>>(`/schedules?page=${page}`)
  const client = useQueryClient()
  const change = useMutation({ mutationFn: ({ path, method, body }: { path: string; method: 'POST' | 'PATCH'; body: object }) => api(path, { method, body }),
    onSuccess: () => { showCreate(false); setEdit(undefined); return client.invalidateQueries({ queryKey: ['api'] }) } })
  return <>
    <Header title="Schedules" detail="Create and manage recurring UTC job schedules." action={writable(user) && <button className="button primary" onClick={() => showCreate(!create)}><Plus size={16} />{create ? 'Close form' : 'New schedule'}</button>} />
    {!!change.error && <ErrorMessage error={change.error} />}
    {create && <ScheduleForm pending={change.isPending} submit={body => change.mutate({ path: '/schedules', method: 'POST', body })} />}
    <section className="panel">
      {list.isPending ? <Pending /> : list.error ? <ErrorMessage error={list.error} retry={() => void list.refetch()} /> : <>
        {list.data.items.length ? <div className="table-scroll"><table><thead><tr><th>Schedule</th><th>Cron (UTC)</th><th>State</th><th>Next due</th>{writable(user) && <th>Actions</th>}</tr></thead>
          <tbody>{list.data.items.map(schedule => <tr key={schedule.id}><td><strong>{schedule.name}</strong><small className="mono">{schedule.job.handler}</small></td>
            <td>{edit === schedule.id ? <form className="cron-edit" onSubmit={e => {
              e.preventDefault()
              change.mutate({ path: `/schedules/${schedule.id}`, method: 'PATCH', body: { cron: new FormData(e.currentTarget).get('cron') } })
            }}><input name="cron" aria-label={`Cron for ${schedule.name}`} defaultValue={schedule.cron} required maxLength={120} />
              <button className="button compact" disabled={change.isPending}>Save</button><button className="button compact" type="button" onClick={() => setEdit(undefined)}>Cancel</button></form> :
              <span className="mono nowrap">{schedule.cron}</span>}</td><td><Status state={schedule.enabled ? 'ACTIVE' : 'OFFLINE'} /></td>
            <td className="quiet nowrap">{schedule.enabled ? datetime(schedule.nextAt) : 'Paused'}</td>
            {writable(user) && <td><div className="row-actions"><button className="button icon-button" aria-label={`Edit cron for ${schedule.name}`} onClick={() => setEdit(schedule.id)}><Pencil size={16} /></button>
              <button className="button compact" disabled={change.isPending} onClick={() => change.mutate({ path: `/schedules/${schedule.id}`, method: 'PATCH', body: { enabled: !schedule.enabled } })}>{schedule.enabled ? 'Pause' : 'Resume'}</button></div></td>}
          </tr>)}</tbody>
        </table></div> : <Empty text="No recurring schedules yet." />}
        <Pager data={list.data} setPage={setPage} />
      </>}
    </section>
  </>
}

function ScheduleForm({ pending, submit }: { pending: boolean; submit: (spec: object) => void }) {
  const [handler, setHandler] = useState('demo')
  const handlers = useRead<string[]>('/handlers')
  const [payload, setPayload] = useState(JSON.stringify(examples.demo, null, 2))
  const [error, setError] = useState<unknown>()
  function send(e: FormEvent<HTMLFormElement>) {
    e.preventDefault()
    setError(undefined)
    const data = new FormData(e.currentTarget)
    try { submit({ name: data.get('name'), cron: data.get('cron'), job: { name: data.get('name'), handler, payload: JSON.parse(payload) } }) }
    catch (error) { setError(error) }
  }
  return <form className="panel form-card" onSubmit={send}>
    {!!error && <ErrorMessage error={error} />}
    <div className="form-grid three"><label>Schedule name<input name="name" maxLength={120} required /></label>
      <label>Cron in UTC<input name="cron" className="mono" required maxLength={120} defaultValue="0 */15 * * * *" /></label>
      <label>Handler<select value={handler} onChange={e => { setHandler(e.target.value); setPayload(JSON.stringify(examples[e.target.value] ?? {}, null, 2)) }}>
        {(handlers.data ?? Object.keys(examples)).map(item => <option key={item}>{item}</option>)}</select></label>
    </div>
    <label>Payload<textarea rows={6} spellCheck={false} value={payload} onChange={e => setPayload(e.target.value)} required /></label>
    <div className="form-actions"><button className="button primary" disabled={pending}><CalendarClock size={16} /> Create schedule</button></div>
  </form>
}
