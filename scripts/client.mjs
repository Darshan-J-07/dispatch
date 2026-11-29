import { setTimeout as delay } from 'node:timers/promises'
import { spawn } from 'node:child_process'

export function localUrl(value = 'http://127.0.0.1:8080') {
  const url = new URL(value)
  if (!['127.0.0.1', 'localhost', '[::1]'].includes(url.hostname) || !['http:', 'https:'].includes(url.protocol)) {
    throw new Error('These scripts require an isolated loopback Dispatch URL')
  }
  return url.origin
}

export async function until(action, accepts, duration = 60000, interval = 250) {
  const deadline = Date.now() + duration
  let previous
  while (Date.now() < deadline) {
    try {
      previous = await action()
    } catch (error) {
      previous = error.message
      await delay(interval)
      continue
    }
    if (accepts(previous)) return previous
    await delay(interval)
  }
  throw new Error(`Condition timed out: ${JSON.stringify(previous)?.slice(0, 500)}`)
}

export function compose(...args) {
  return new Promise((resolve, reject) => {
    const child = spawn('docker', ['compose', ...args], { stdio: 'inherit' })
    child.on('error', reject)
    child.on('exit', code => code === 0 ? resolve() : reject(new Error('Docker Compose exited with status ' + code)))
  })
}

export async function connect(base = localUrl(process.env.DISPATCH_URL), password = process.env.ADMIN_PASSWORD, username = 'admin') {
  if (!password) throw new Error('Set the local fixture account password in the environment')
  const cookies = new Map()
  let csrf
  async function request(path, options = {}) {
    const headers = new Headers({ Accept: 'application/json' })
    if (cookies.size) headers.set('Cookie', Array.from(cookies, ([key, value]) => `${key}=${value}`).join('; '))
    if (options.method && csrf) headers.set(csrf.header, csrf.token)
    if (options.key) headers.set('Idempotency-Key', options.key)
    let body = options.body
    if (body && !(body instanceof URLSearchParams)) {
      headers.set('Content-Type', 'application/json')
      body = JSON.stringify(body)
    }
    const response = await fetch(base + '/api/v1' + path, { headers, body, method: options.method,
      signal: AbortSignal.timeout(8000), redirect: 'error' })
    for (const cookie of response.headers.getSetCookie()) {
      const item = cookie.slice(0, cookie.indexOf(';'))
      const pos = item.indexOf('=')
      cookies.set(item.slice(0, pos), item.slice(pos + 1))
    }
    const value = response.status === 204 ? null : await response.json()
    if (!response.ok) throw new Error(`${response.status} ${path} ${value?.detail ?? ''}`)
    return value
  }
  csrf = await request('/auth/csrf')
  await request('/auth/login', { method: 'POST', body: new URLSearchParams({ username, password }) })
  csrf = await request('/auth/csrf')
  return request
}

export const terminal = new Set(['SUCCEEDED', 'FAILED', 'DEAD_LETTERED', 'CANCELLED'])
