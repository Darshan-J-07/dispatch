import { useMutation, useQueryClient } from '@tanstack/react-query'
import { ArrowRight, Network, Plus, X } from 'lucide-react'
import { useState, type FormEvent } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { api, datetime, useRead, writable, type Page, type User, type Workflow, type WorkflowDetail } from './api'
import { Empty, ErrorMessage, Header, Pager, Panel, Pending, Status } from './ui'

export const workflowExample = [
  { key: 'prepare', job: { name: 'Prepare data', handler: 'json-transform', payload: { data: { value: 24 }, rename: { value: 'count' } } } },
  { key: 'checksum', dependsOn: ['prepare'], job: { name: 'Compute checksum', handler: 'sha256', payload: { text: 'dispatch-sample' } } },
  { key: 'analyze', dependsOn: ['prepare'], job: { name: 'Analyze data', handler: 'aggregate', payload: { values: [24, 31, 27] } } },
  { key: 'summarize', dependsOn: ['checksum', 'analyze'], job: { name: 'Generate report', handler: 'report', payload: { title: 'Run report', values: [24, 31, 27] } } },
]

export function Workflows({ user }: { user: User }) {
  const [page, setPage] = useState(0)
  const list = useRead<Page<Workflow>>(`/workflows?page=${page}`)
  return <>
    <Header title="Workflows" detail="Track job dependencies and execution progress." action={writable(user) && <Link className="button primary" to="/workflows/new"><Plus size={16} /> Create workflow</Link>} />
    <section className="panel">
      {list.isPending ? <Pending /> : list.error ? <ErrorMessage error={list.error} retry={() => void list.refetch()} /> : <>
        {list.data.items.length ? <div className="table-scroll"><table><thead><tr><th>Workflow</th><th>Status</th><th>Progress</th><th>Created</th></tr></thead>
          <tbody>{list.data.items.map(workflow => <tr key={workflow.id}><td><Link className="table-link" to={`/workflows/${workflow.id}`}>{workflow.name}</Link><small>{workflow.policy === 'REQUIRE_SUCCESS' ? 'Require success' : 'All parents terminal'}</small></td>
            <td><Status state={workflow.state} /></td><td><div className="progress-line"><progress max={workflow.total} value={workflow.completed} /><span>{workflow.completed}/{workflow.total}</span></div></td>
            <td className="quiet nowrap">{datetime(workflow.createdAt)}</td></tr>)}</tbody>
        </table></div> : <Empty text="No workflows yet." />}
        <Pager setPage={setPage} data={list.data} />
      </>}
    </section>
  </>
}

export function CreateWorkflow() {
  const [nodes, setNodes] = useState(JSON.stringify(workflowExample, null, 2))
  const [error, setError] = useState<unknown>()
  const nav = useNavigate()
  const client = useQueryClient()
  const mutation = useMutation({ mutationFn: (body: object) => api<WorkflowDetail>('/workflows', { method: 'POST', body }),
    onSuccess: value => { void client.invalidateQueries({ queryKey: ['api'] }); nav(`/workflows/${value.workflow.id}`) } })
  function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault()
    setError(undefined)
    const form = new FormData(e.currentTarget)
    try { mutation.mutate({ name: form.get('name'), policy: form.get('policy'), nodes: JSON.parse(nodes) }) }
    catch (error) { setError(error) }
  }
  return <>
    <Header title="Create workflow" detail="Define a directed graph and choose how failures affect dependent jobs." trail={{ to: '/workflows', text: 'Workflows' }} />
    <form className="panel form-card" onSubmit={submit}>
      {(error || mutation.error) ? <ErrorMessage error={error || mutation.error} /> : null}
      <div className="form-grid"><label>Workflow name<input name="name" maxLength={120} placeholder="Daily processing pipeline" required /></label>
        <label>Failure policy<select name="policy"><option value="REQUIRE_SUCCESS">Require successful prerequisites</option><option value="ALL_TERMINAL">Run after all prerequisites finish</option></select></label></div>
      <label>Workflow nodes <span className="field-note">JSON array with node keys and dependencies</span><textarea rows={18} spellCheck={false} value={nodes} onChange={e => setNodes(e.target.value)} required /></label>
      <div className="form-actions"><Link className="button" to="/workflows">Cancel</Link><button className="button primary" disabled={mutation.isPending}><Network size={16} />Create workflow</button></div>
    </form>
  </>
}

export function WorkflowDetails({ user }: { user: User }) {
  const { id } = useParams()
  const info = useRead<WorkflowDetail>(`/workflows/${id}`)
  const client = useQueryClient()
  const cancel = useMutation({ mutationFn: () => api(`/workflows/${id}/cancel`, { method: 'POST' }), onSuccess: () => client.invalidateQueries({ queryKey: ['api'] }) })
  if (info.isPending) return <Pending />
  if (info.error) return <ErrorMessage error={info.error} />
  const data = info.data
  const workflow = data.workflow
  return <>
    <Header title={workflow.name} detail={workflow.id} trail={{ to: '/workflows', text: 'Workflows' }} action={writable(user) && workflow.state === 'RUNNING' &&
      <button className="button danger" disabled={cancel.isPending} onClick={() => cancel.mutate()}><X size={16} /> Cancel workflow</button>} />
    {!!cancel.error && <ErrorMessage error={cancel.error} />}
    <Panel title="Progress" note={`${workflow.completed} of ${workflow.total} nodes reached a terminal state`} action={<Status state={workflow.state} />}>
      <progress className="wide-progress" aria-label="Workflow progress" value={workflow.completed} max={workflow.total} />
    </Panel>
    <Panel title="Dependency graph" note="Select a node to inspect its job."><WorkflowGraph data={data} /></Panel>
    <Panel title="Workflow jobs">
      <div className="table-scroll"><table><thead><tr><th>Node</th><th>Job</th><th>Prerequisites</th><th>State</th></tr></thead>
        <tbody>{data.nodes.map(node => <tr key={node.key}><td className="mono">{node.key}</td>
          <td><Link className="table-link" to={`/jobs/${node.jobId}`}>{node.name}</Link></td>
          <td className="mono">{data.edges.filter(edge => edge.node === node.key).map(edge => edge.dependsOn).join(', ') || '—'}</td><td><Status state={node.state} /></td></tr>)}</tbody>
      </table></div>
    </Panel>
  </>
}

export function graphLayout(data: Pick<WorkflowDetail, 'nodes' | 'edges'>) {
  const parentCount = new Map(data.nodes.map(node => [node.key, 0]))
  const children = new Map(data.nodes.map(node => [node.key, [] as string[]]))
  const depth = new Map(data.nodes.map(node => [node.key, 0]))
  for (const edge of data.edges) {
    parentCount.set(edge.node, (parentCount.get(edge.node) ?? 0) + 1)
    children.get(edge.dependsOn)?.push(edge.node)
  }
  const ready = data.nodes.filter(node => parentCount.get(node.key) === 0).map(node => node.key)
  for (let i = 0; i < ready.length; i++) {
    for (const child of children.get(ready[i]) ?? []) {
      const count = (parentCount.get(child) ?? 1) - 1
      parentCount.set(child, count)
      depth.set(child, Math.max(depth.get(child) ?? 0, (depth.get(ready[i]) ?? 0) + 1))
      if (count === 0) ready.push(child)
    }
  }
  const counts: number[] = []
  const positions = new Map<string, { x: number; y: number }>()
  for (const node of data.nodes) {
    const level = depth.get(node.key) ?? 0
    positions.set(node.key, { x: 18 + 230 * level, y: 18 + 92 * (counts[level] ?? 0) })
    counts[level] = (counts[level] ?? 0) + 1
  }
  return { positions, width: Math.max(1, counts.length) * 230 - 12, height: Math.max(1, ...counts) * 92 + 6 }
}

function WorkflowGraph({ data }: { data: WorkflowDetail }) {
  const { positions, width, height } = graphLayout(data)
  return <div className="graph-scroll" tabIndex={0} aria-label="Workflow dependency graph"><div className="graph" style={{ width, height }}>
    <svg className="edges" width={width} height={height} aria-hidden="true">
      <defs><marker id="arrow" markerWidth="6" markerHeight="6" refX="5" refY="3" orient="auto"><path d="M0,0 L6,3 L0,6" fill="none" stroke="currentColor" /></marker></defs>
      {data.edges.map(({ node, dependsOn }) => {
        const from = positions.get(dependsOn)
        const to = positions.get(node)
        if (!from || !to) return null
        const a = from.x + 166, b = to.x - 5, y = from.y + 33, z = to.y + 33
        return <path key={`${dependsOn}-${node}`} d={`M${a},${y} C${a + 30},${y} ${b - 30},${z} ${b},${z}`}
          fill="none" stroke="currentColor" markerEnd="url(#arrow)" />
      })}
    </svg>
    {data.nodes.map(node => {
      const point = positions.get(node.key)!
      return <Link className="graph-node" style={{ left: point.x, top: point.y }} key={node.key} to={`/jobs/${node.jobId}`}>
        <span>{node.name} <ArrowRight size={12} /></span><Status state={node.state} />
      </Link>
    })}
  </div></div>
}
