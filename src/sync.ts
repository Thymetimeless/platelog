// Talks to the Kalculator server (server/server.py). localStorage stays the working copy so the app keeps working
// offline; every change is queued here and sent in order whenever the server is reachable.

export interface Op { method: 'PUT' | 'DELETE'; path: string; body?: unknown }
export interface ServerData { entries: unknown[]; kv: Record<string, unknown> }

const QUEUE = 'platelog.queue'
let enabled = false // true once an account is in use on this device; off for dev and local-only use
let flushing: Promise<void> | null = null
let onSignedOut: () => void = () => {}

export const setEnabled = (v: boolean) => (enabled = v)
export const setSignedOutHandler = (fn: () => void) => (onSignedOut = fn)

function readQueue(): Op[] {
  try {
    return JSON.parse(localStorage.getItem(QUEUE) || '[]')
  } catch {
    return []
  }
}
const saveQueue = (q: Op[]) => localStorage.setItem(QUEUE, JSON.stringify(q))
export const pending = () => readQueue().length

async function request(method: string, path: string, body?: unknown): Promise<Response> {
  return fetch(`api/${path}`, {
    method,
    credentials: 'same-origin',
    headers: { 'Content-Type': 'application/json', 'X-PlateLog': '1' },
    body: body === undefined ? undefined : JSON.stringify(body),
    signal: AbortSignal.timeout(20_000),
  })
}

/** Adds a change; a newer write to the same key/entry replaces an older one that has not been sent yet. */
export function queue(op: Op) {
  if (!enabled) return
  saveQueue([...readQueue().filter((o) => o.path !== op.path), op])
  void flush()
}

/** Sends queued changes in order. Stops at the first failure and keeps the rest for the next try. */
export function flush(): Promise<void> {
  // Reset via .finally so it runs after the assignment: an empty queue would otherwise finish synchronously,
  // clear `flushing` first, and leave a settled promise stuck in it that blocks every later flush.
  flushing ??= sendQueued().finally(() => (flushing = null))
  return flushing
}

async function sendQueued() {
  for (let q = readQueue(); q.length; q = readQueue()) {
    const op = q[0]
    let res: Response
    try {
      res = await request(op.method, op.path, op.body)
    } catch {
      return // offline: try again later
    }
    if (res.status === 401) return onSignedOut()
    if (res.status >= 500) return
    // 2xx: done. 4xx: the server will never accept it, so drop it rather than block the queue forever.
    // Remove it only if it is still first: a newer write to the same path may have replaced it meanwhile.
    const now = readQueue()
    if (now.length && JSON.stringify(now[0]) === JSON.stringify(op)) saveQueue(now.slice(1))
  }
}

/** Signed-in username, null if the server says "not signed in", undefined if there is no reachable server. */
export async function me(): Promise<string | null | undefined> {
  try {
    const res = await request('GET', 'me')
    if (res.status === 401) return null
    if (!res.ok || !res.headers.get('content-type')?.includes('json')) return undefined // e.g. dev server, no API
    return (await res.json()).username
  } catch {
    return undefined
  }
}

export async function login(username: string, password: string): Promise<string> {
  let res: Response
  try {
    res = await request('POST', 'login', { username, password })
  } catch {
    throw new Error('Cannot reach the Kalculator server. Check your connection (Tailscale on?).')
  }
  const body = await res.json().catch(() => ({}))
  if (!res.ok) throw new Error(body.error || `Sign-in failed (${res.status})`)
  return body.username
}

export async function logout() {
  await request('POST', 'logout').catch(() => {})
  saveQueue([])
  enabled = false
}

/** The account's data, or null when offline or while local changes are still waiting to be sent. */
export async function pull(): Promise<ServerData | null> {
  await flush()
  if (pending()) return null // never overwrite changes the server has not seen yet
  try {
    const res = await request('GET', 'data')
    return res.ok ? await res.json() : null
  } catch {
    return null
  }
}

/** First sign-in from a device that already has a diary: send all of it in one request. */
export async function upload(data: ServerData): Promise<boolean> {
  try {
    return (await request('PUT', 'data', data)).ok
  } catch {
    return false
  }
}
