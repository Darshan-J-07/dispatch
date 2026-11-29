import { QueryClient, QueryClientProvider, useMutation, useQueryClient } from '@tanstack/react-query'
import { ArchiveX, CalendarClock, ChartNoAxesCombined, LayoutDashboard, ListOrdered, ListTodo, LogOut, Menu, Moon, Network, Server, Settings as SettingsIcon, Sun, X } from 'lucide-react'
import { lazy, Suspense, useEffect, useState, type FormEvent, type ReactNode } from 'react'
import { createRoot } from 'react-dom/client'
import { BrowserRouter, Link, Navigate, NavLink, Route, Routes, useLocation } from 'react-router-dom'
import { api, ApiError, clearCsrf, login, useRead, writable, type User } from './api'
import { Jobs, JobDetails, SubmitJob } from './jobs'
import { Schedules, WorkerDetails, Workers } from './resources'
import { Banner, ErrorMessage, Header, Panel, Pending } from './ui'
import { CreateWorkflow, WorkflowDetails, Workflows } from './workflows'
import './style.css'
import './dashboard.css'
import './console-refinement.css'

const Overview = lazy(() => import('./overview').then(module => ({ default: module.Overview })))

const client = new QueryClient({ defaultOptions: { queries: { staleTime: 1500, retry: false, refetchOnWindowFocus: true } } })
const nav = [
  { title: 'Execution', links: [
    { label: 'Overview', path: '/', Icon: LayoutDashboard }, { label: 'Jobs', path: '/jobs', Icon: ListTodo },
    { label: 'Workflows', path: '/workflows', Icon: Network }, { label: 'Schedules', path: '/schedules', Icon: CalendarClock },
    { label: 'Dead-letter queue', path: '/dead-letter', Icon: ArchiveX },
  ] },
  { title: 'Operations', links: [
    { label: 'Workers', path: '/workers', Icon: Server }, { label: 'Monitoring', path: '/monitoring', Icon: ChartNoAxesCombined },
    { label: 'Settings', path: '/settings', Icon: SettingsIcon },
  ] },
]

function Logo() {
  return <span className="brand"><span className="brand-mark"><ListOrdered size={21} aria-hidden="true" /></span><span>Dispatch<small>Execution console</small></span></span>
}

function App() {
  const me = useRead<User>('/auth/me')
  const [theme, setTheme] = useState(() => localStorage.getItem('dispatch-theme') === 'light' ? 'light' : 'dark')
  useEffect(() => { document.documentElement.dataset.theme = theme; localStorage.setItem('dispatch-theme', theme) }, [theme])
  function toggle() { setTheme(value => value === 'dark' ? 'light' : 'dark') }
  if (me.isPending) return <div className="auth-page"><Pending /></div>
  if (me.error instanceof ApiError && me.error.status === 401) return <SignIn theme={theme} toggle={toggle} />
  if (me.error) return <div className="auth-page"><ErrorMessage error={me.error} retry={() => void me.refetch()} /></div>
  return <Console user={me.data} theme={theme} toggle={toggle} />
}

function SignIn({ theme, toggle }: { theme: string; toggle: () => void }) {
  const cache = useQueryClient()
  const mutation = useMutation({ mutationFn: ({ username, password }: { username: string; password: string }) => login(username, password),
    onSuccess: user => { cache.removeQueries({ predicate: q => q.queryKey[1] !== '/auth/me' }); cache.setQueryData(['api', '/auth/me'], user) } })
  function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault()
    const form = new FormData(e.currentTarget)
    mutation.mutate({ username: String(form.get('username')), password: String(form.get('password')) })
  }
  return <main className="auth-page">
    <button className="button icon-button auth-theme" onClick={toggle} aria-label="Toggle theme">{theme === 'dark' ? <Sun size={18} /> : <Moon size={18} />}</button>
    <div className="auth-content"><Logo /><form className="panel form-card" onSubmit={submit}>
      <div><h1>Sign in</h1><p>Access the Dispatch execution console.</p></div>
      {!!mutation.error && <ErrorMessage error={mutation.error} />}
      <label>Username<input name="username" autoComplete="username" maxLength={64} required /></label>
      <label>Password<input name="password" type="password" autoComplete="current-password" required /></label>
      <button className="button primary auth-submit" disabled={mutation.isPending}>{mutation.isPending ? 'Signing in…' : 'Sign in'}</button>
    </form></div>
  </main>
}

function Console({ user, theme, toggle }: { user: User; theme: string; toggle: () => void }) {
  const cache = useQueryClient()
  const [drawer, setDrawer] = useState(false)
  const [live, setLive] = useState(false)
  const location = useLocation()
  const logout = useMutation({ mutationFn: () => api('/auth/logout', { method: 'POST' }),
    onSuccess: async () => {
      clearCsrf()
      cache.removeQueries({ predicate: q => q.queryKey[1] !== '/auth/me' })
      await cache.invalidateQueries({ queryKey: ['api', '/auth/me'] })
    } })
  useEffect(() => {
    const source = new EventSource('/api/v1/events')
    const refresh = () => { void cache.invalidateQueries({ queryKey: ['api'], predicate: q => q.queryKey[1] !== '/auth/me' }) }
    source.onopen = () => setLive(true)
    source.onerror = () => { setLive(false); void cache.invalidateQueries({ queryKey: ['api', '/auth/me'] }) }
    source.addEventListener('refresh', refresh)
    const fallback = window.setInterval(() => { if (source.readyState !== EventSource.OPEN) refresh() }, 5000)
    return () => { source.close(); window.clearInterval(fallback) }
  }, [cache, user.username])
  const active = nav.flatMap(group => group.links).find(link => link.path === '/' ? location.pathname === '/' : location.pathname.startsWith(link.path))
  function protectedPage(child: ReactNode) { return writable(user) ? child : <Navigate to="/jobs" replace /> }
  return <div className="shell">
    <a className="skip" href="#main">Skip to content</a>
    {drawer && <button className="scrim" aria-label="Close navigation" onClick={() => setDrawer(false)} />}
    <aside className={`sidebar ${drawer ? 'opened' : ''}`}>
      <div className="sidebar-top"><Link to="/" onClick={() => setDrawer(false)}><Logo /></Link><button className="button icon-button sidebar-close" onClick={() => setDrawer(false)} aria-label="Close navigation"><X size={18} /></button></div>
      <nav aria-label="Main navigation">{nav.map(group => <div className="nav-group" key={group.title}><div className="nav-title">{group.title}</div>
        {group.links.map(({ label, path, Icon }) => <NavLink key={path} to={path} end={path === '/'} onClick={() => setDrawer(false)}><Icon size={17} />{label}</NavLink>)}</div>)}</nav>
      <div className="sidebar-bottom"><span className="avatar">{user.username.slice(0, 2).toUpperCase()}</span>
        <div><strong>{user.username}</strong><small>{user.roles.map(role => role === 'ADMIN' ? 'Administrator' : role.charAt(0) + role.slice(1).toLowerCase()).join(', ')}</small></div>
        <button className="icon-button ghost" title="Sign out" aria-label="Sign out" onClick={() => logout.mutate()} disabled={logout.isPending}><LogOut size={17} /></button></div>
    </aside>
    <div className="workspace">
      <div className="topbar"><div className="top-left"><button className="icon-button ghost mobile-menu" aria-label="Open navigation" onClick={() => setDrawer(true)}><Menu size={21} /></button>
        <span>Dispatch</span><span className="slash" aria-hidden="true">/</span><strong>{active?.label ?? 'Console'}</strong></div>
        <div className="top-actions"><span className="live" role="status"><i className={live ? 'dot green' : 'dot amber'} />{live ? 'Live' : 'Reconnecting'}</span>
          <button className="icon-button ghost" onClick={toggle} aria-label="Toggle theme" title="Toggle theme">{theme === 'dark' ? <Sun size={17} /> : <Moon size={17} />}</button>
          <Link className="icon-button ghost help" to="/settings" aria-label="Console settings"><SettingsIcon size={17} /></Link>
        </div>
      </div>
      <main className="content" id="main">
        {!!logout.error && <ErrorMessage error={logout.error} />}
        <Suspense fallback={<Pending />}><Routes>
          <Route path="/" element={<Overview user={user} />} />
          <Route path="/jobs" element={<Jobs user={user} />} />
          <Route path="/jobs/new" element={protectedPage(<SubmitJob />)} />
          <Route path="/jobs/:id" element={<JobDetails key={location.pathname} user={user} />} />
          <Route path="/workers" element={<Workers />} />
          <Route path="/workers/:id" element={<WorkerDetails />} />
          <Route path="/workflows" element={<Workflows user={user} />} />
          <Route path="/workflows/new" element={protectedPage(<CreateWorkflow />)} />
          <Route path="/workflows/:id" element={<WorkflowDetails user={user} />} />
          <Route path="/schedules" element={<Schedules user={user} />} />
          <Route path="/dead-letter" element={<Jobs key="dead" user={user} dead />} />
          <Route path="/monitoring" element={<Overview user={user} monitoring />} />
          <Route path="/settings" element={<Settings user={user} theme={theme} toggle={toggle} />} />
          <Route path="*" element={<Navigate to="/" replace />} />
        </Routes></Suspense>
      </main>
    </div>
  </div>
}

function Settings({ user, theme, toggle }: { user: User; theme: string; toggle: () => void }) {
  return <>
    <Header title="Settings" detail="Manage console preferences and view your session permissions." />
    <Panel title="Appearance"><div className="settings-row"><div><strong>Color theme</strong><p>Stored in this browser.</p></div><button className="button" onClick={toggle} aria-label={theme === 'dark' ? 'Switch to light theme' : 'Switch to dark theme'}>{theme === 'dark' ? <Moon size={16} /> : <Sun size={16} />}{theme === 'dark' ? 'Dark' : 'Light'}</button></div></Panel>
    <Panel title="Session"><dl className="details-grid"><div><dt>Signed in as</dt><dd>{user.username}</dd></div><div><dt>Role</dt><dd>{user.roles.join(', ')}</dd></div>
      <div><dt>Data visibility</dt><dd>{user.roles.includes('ADMIN') ? 'All jobs and workflows' : 'Owned jobs and workflows'}</dd></div>
      <div><dt>Changes</dt><dd>{writable(user) ? 'Enabled' : 'Read only'}</dd></div></dl></Panel>
    {!writable(user) && <Banner title="Viewer access">You can inspect permitted resources and cluster health.</Banner>}
  </>
}

createRoot(document.getElementById('root')!).render(<QueryClientProvider client={client}><BrowserRouter><App /></BrowserRouter></QueryClientProvider>)
