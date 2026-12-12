import { describe, expect, it, vi } from 'vitest'
import { ApiError, restApi } from './api'
import { conversation } from '../test/fakes'

const tokens = { getAccessToken: async () => 'tok' }
const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status })

describe('restApi', () => {
  it('lists conversations with a bearer token', async () => {
    const list = [conversation('c1')]
    const fetchImpl = vi.fn().mockResolvedValue(json(list))

    expect(await restApi('https://api.example', tokens, fetchImpl).conversations()).toEqual(list)
    expect(fetchImpl).toHaveBeenCalledWith('https://api.example/api/v1/conversations?limit=100', {
      headers: { 'Content-Type': 'application/json', Authorization: 'Bearer tok' },
    })
  })

  it('starts a direct conversation', async () => {
    const fetchImpl = vi.fn().mockResolvedValue(json(conversation('c1'), 201))

    expect((await restApi('', tokens, fetchImpl).startDirect('amina')).id).toBe('c1')
    expect(fetchImpl.mock.calls[0][1]).toMatchObject({
      method: 'POST',
      body: '{"type":"DIRECT","peerId":"amina"}',
    })
  })

  it('searches users with the query encoded and passes the abort signal', async () => {
    const users = [{ id: 'u1', name: 'Amina' }]
    const fetchImpl = vi.fn().mockResolvedValue(json({ users }))
    const signal = new AbortController().signal

    expect(await restApi('', tokens, fetchImpl).searchUsers('am &x', signal)).toEqual(users)
    expect(fetchImpl.mock.calls[0][0]).toBe('/api/v1/users?q=am%20%26x')
    expect(fetchImpl.mock.calls[0][1].signal).toBe(signal)
  })

  it('turns a problem document into an ApiError with its detail', async () => {
    const fetchImpl = vi.fn().mockResolvedValue(json({ detail: 'Unknown users: ghost.' }, 400))

    const error = await restApi('', tokens, fetchImpl)
      .startDirect('ghost')
      .catch((e: unknown) => e)
    expect(error).toBeInstanceOf(ApiError)
    expect(error).toMatchObject({
      status: 400,
      detail: 'Unknown users: ghost.',
      message: 'Unknown users: ghost.',
    })
  })

  it('an error without a problem document still has its status', async () => {
    const fetchImpl = vi.fn().mockResolvedValue(new Response('oops', { status: 503 }))

    await expect(restApi('', tokens, fetchImpl).conversations()).rejects.toMatchObject({
      status: 503,
      detail: null,
      message: 'Request failed: 503',
    })
  })

  it('does not call the server when signed out', async () => {
    const fetchImpl = vi.fn()
    const api = restApi('', { getAccessToken: async () => null }, fetchImpl)

    await expect(api.conversations()).rejects.toMatchObject({ status: 401 })
    expect(fetchImpl).not.toHaveBeenCalled()
  })

  it('presigns an upload and asks for a media URL with the ids encoded (4.1)', async () => {
    const target = { mediaId: 'm1', uploadUrl: 'u', method: 'PUT', headers: {}, expiresAt: 1 }
    const fetchImpl = vi
      .fn()
      .mockResolvedValueOnce(json(target))
      .mockResolvedValueOnce(json({ url: 'g', expiresAt: 2 }))
    const api = restApi('', tokens, fetchImpl)

    expect(await api.presign('c1', 'image/jpeg', 42)).toEqual(target)
    expect(fetchImpl.mock.calls[0]).toEqual([
      '/api/v1/media/presign',
      expect.objectContaining({
        method: 'POST',
        body: '{"conversationId":"c1","mime":"image/jpeg","size":42}',
      }),
    ])
    expect(await api.mediaUrl('c 1', 'm/1', 'thumb')).toEqual({ url: 'g', expiresAt: 2 })
    expect(fetchImpl.mock.calls[1][0]).toBe('/api/v1/media/c%201/m%2F1?variant=thumb')
  })
})
