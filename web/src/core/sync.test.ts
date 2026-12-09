import { describe, expect, it, vi } from 'vitest'
import { httpSync } from './sync'
import { syncOf } from '../test/fakes'

describe('httpSync', () => {
  it('posts the cursors with a bearer token and returns the body', async () => {
    const body = syncOf([{ id: 'c', seqs: [1] }])
    const fetchImpl = vi.fn().mockResolvedValue(new Response(JSON.stringify(body), { status: 200 }))
    const sync = httpSync('https://api.example', { getAccessToken: async () => 'tok' }, fetchImpl)

    expect(await sync({ c: 0 })).toEqual(body)
    expect(fetchImpl).toHaveBeenCalledWith('https://api.example/api/v1/sync', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: 'Bearer tok' },
      body: '{"cursors":{"c":0}}',
    })
  })

  it('fails on a non-2xx answer', async () => {
    const fetchImpl = vi.fn().mockResolvedValue(new Response('', { status: 401 }))
    const sync = httpSync('', { getAccessToken: async () => 'tok' }, fetchImpl)
    await expect(sync({})).rejects.toThrow('401')
  })

  it('does not call the server when signed out', async () => {
    const fetchImpl = vi.fn()
    const sync = httpSync('', { getAccessToken: async () => null }, fetchImpl)
    await expect(sync({})).rejects.toThrow('Signed out')
    expect(fetchImpl).not.toHaveBeenCalled()
  })

  it('uses the global fetch by default', async () => {
    const spy = vi
      .spyOn(globalThis, 'fetch')
      .mockResolvedValue(new Response(JSON.stringify(syncOf([])), { status: 200 }))
    await httpSync('', { getAccessToken: async () => 'tok' })({})
    expect(spy).toHaveBeenCalledWith('/api/v1/sync', expect.anything())
    spy.mockRestore()
  })
})
