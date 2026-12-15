import { beforeEach, describe, expect, it, vi } from 'vitest'
import * as sync from './sync.ts'

// Node 24 has its own global localStorage, so stub it (plain assignment does not replace it).
const mem = new Map<string, string>()
vi.stubGlobal('localStorage', {
  getItem: (k: string) => mem.get(k) ?? null, setItem: (k: string, v: string) => void mem.set(k, v),
  removeItem: (k: string) => void mem.delete(k), clear: () => mem.clear(), key: () => null, length: 0,
})

let sent: string[] = []
let mode: 'ok' | 'offline' | 'unauthorized' | 'reject' = 'ok'
vi.stubGlobal('fetch', vi.fn(async (url: string, init: RequestInit) => {
  if (mode === 'offline') throw new TypeError('Failed to fetch')
  sent.push(`${init.method} ${url} ${init.body ?? ''}`)
  return new Response('{}', { status: mode === 'unauthorized' ? 401 : mode === 'reject' ? 400 : 200 })
}))

beforeEach(async () => {
  mem.clear()
  sent = []
  mode = 'ok'
  sync.setEnabled(true)
  await sync.flush()
})

describe('sync queue', () => {
  it('does nothing while no account is in use', async () => {
    sync.setEnabled(false)
    sync.queue({ method: 'PUT', path: 'kv/water', body: { a: 1 } })
    await sync.flush()
    expect(sent).toEqual([])
    expect(sync.pending()).toBe(0)
  })

  it('keeps changes while offline and sends them in order later', async () => {
    mode = 'offline'
    sync.queue({ method: 'PUT', path: 'entries/e1', body: { id: 'e1' } })
    sync.queue({ method: 'DELETE', path: 'entries/e0' })
    await sync.flush()
    expect(sync.pending()).toBe(2)
    mode = 'ok'
    await sync.flush()
    expect(sent).toEqual(['PUT api/entries/e1 {"id":"e1"}', 'DELETE api/entries/e0 '])
    expect(sync.pending()).toBe(0)
  })

  it('sends only the newest unsent write for the same key', async () => {
    mode = 'offline'
    sync.queue({ method: 'PUT', path: 'kv/water', body: { d: 1 } })
    sync.queue({ method: 'PUT', path: 'kv/water', body: { d: 2 } })
    await sync.flush() // let the offline attempt finish
    expect(sync.pending()).toBe(1)
    mode = 'ok'
    await sync.flush()
    expect(sent).toEqual(['PUT api/kv/water {"d":2}'])
  })

  it('stops and reports a signed-out session, keeping the change', async () => {
    const handler = vi.fn()
    sync.setSignedOutHandler(handler)
    mode = 'unauthorized'
    sync.queue({ method: 'PUT', path: 'kv/weights', body: [] })
    await sync.flush()
    expect(handler).toHaveBeenCalled()
    expect(sync.pending()).toBe(1)
  })

  it('drops a change the server rejects so it cannot block the queue', async () => {
    mode = 'reject'
    sync.queue({ method: 'PUT', path: 'entries/bad', body: {} })
    await sync.flush()
    expect(sync.pending()).toBe(0)
  })
})
