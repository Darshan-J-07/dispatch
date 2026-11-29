import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { BrowserRouter } from 'react-router-dom'
import { JobsTable, Pager, Status } from './ui'
import { duration, writable } from './api'
import { graphLayout } from './workflows'

afterEach(cleanup)

describe('console UI', () => {
  it('presents readable job statuses and empty results', () => {
    render(<BrowserRouter><Status state="DEAD_LETTERED" /><JobsTable jobs={[]} /></BrowserRouter>)
    expect(screen.getByText('Dead-lettered')).toBeVisible()
    expect(screen.getByText('No jobs match this view.')).toBeVisible()
  })

  it('provides keyboard-addressable paging controls', () => {
    const setPage = vi.fn()
    render(<Pager data={{ items: [], page: 0, size: 20, hasMore: true }} setPage={setPage} />)
    expect(screen.getByRole('button', { name: 'Previous page' })).toBeDisabled()
    fireEvent.click(screen.getByRole('button', { name: 'Next page' }))
    expect(setPage).toHaveBeenCalledWith(1)
  })

  it('lays out the join after its longest prerequisite path', () => {
    const nodes = ['join', 'long', 'short', 'root'].map(key => ({ key, jobId: key, name: key, state: 'SCHEDULED' as const }))
    const edges = [{ node: 'join', dependsOn: 'long' }, { node: 'join', dependsOn: 'short' }, { node: 'long', dependsOn: 'root' }]
    const { positions } = graphLayout({ nodes, edges })
    expect(positions.get('root')!.x).toBeLessThan(positions.get('long')!.x)
    expect(positions.get('long')!.x).toBeLessThan(positions.get('join')!.x)
  })

  it('uses role and duration information from the API', () => {
    expect(writable({ username: 'fixture', roles: ['VIEWER'] })).toBe(false)
    expect(writable({ username: 'fixture', roles: ['DEVELOPER'] })).toBe(true)
    expect(duration(null)).toBe('—')
    expect(duration(1540)).toBe('1.54 s')
  })
})
