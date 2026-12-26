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

  it('deletes a message for everyone: DELETE with the ids encoded, 204 has no body (4.4)', async () => {
    const fetchImpl = vi.fn().mockResolvedValue(new Response(null, { status: 204 }))

    await expect(restApi('', tokens, fetchImpl).deleteMessage('c 1', 7)).resolves.toBeUndefined()
    expect(fetchImpl.mock.calls[0]).toEqual([
      '/api/v1/conversations/c%201/messages/7',
      expect.objectContaining({ method: 'DELETE' }),
    ])
  })

  it('keeps Retry-After in seconds on an error, else null (4.4)', async () => {
    const fetchImpl = vi
      .fn()
      .mockResolvedValueOnce(new Response('{}', { status: 503, headers: { 'Retry-After': '2' } }))
      .mockResolvedValueOnce(
        new Response('{}', { status: 429, headers: { 'Retry-After': 'soon' } }),
      )
      .mockResolvedValueOnce(json({ detail: 'Too old.' }, 409))
    const api = restApi('', tokens, fetchImpl)

    await expect(api.deleteMessage('c', 1)).rejects.toMatchObject({
      status: 503,
      retryAfterMs: 2_000,
    })
    await expect(api.deleteMessage('c', 1)).rejects.toMatchObject({
      status: 429,
      retryAfterMs: null,
    })
    await expect(api.deleteMessage('c', 1)).rejects.toMatchObject({
      status: 409,
      retryAfterMs: null,
    })
  })

  it('reads the flags on for me (5.1)', async () => {
    const fetchImpl = vi.fn().mockResolvedValue(json({ flags: ['ai-summary'] }))

    expect(await restApi('', tokens, fetchImpl).flags()).toEqual(['ai-summary'])
    expect(fetchImpl.mock.calls[0][0]).toBe('/api/v1/flags')
  })

  it('switches AI summaries with a PATCH and returns the conversation (5.2)', async () => {
    const updated = { ...conversation('c1', { type: 'GROUP' }), summaryEnabled: true }
    const fetchImpl = vi.fn().mockResolvedValue(json(updated))

    expect(await restApi('', tokens, fetchImpl).setSummaryEnabled('c 1', true)).toEqual(updated)
    expect(fetchImpl.mock.calls[0]).toEqual([
      '/api/v1/conversations/c%201',
      expect.objectContaining({ method: 'PATCH', body: '{"summaryEnabled":true}' }),
    ])
  })

  it('creates a group, changes its members and makes an admin (7.1)', async () => {
    const group = conversation('c1', { type: 'GROUP', title: 'Family' })
    const fetchImpl = vi.fn().mockImplementation(async () => json(group))
    const api = restApi('', tokens, fetchImpl)

    expect(await api.createGroup('Family', ['amina', 'salma'])).toEqual(group)
    expect(await api.changeMembers('c 1', { add: ['karim'] })).toEqual(group)
    expect(await api.makeAdmin('c 1', 'a/b')).toEqual(group)

    expect(fetchImpl.mock.calls.map(([url, init]) => [init.method, url, init.body])).toEqual([
      [
        'POST',
        '/api/v1/conversations',
        '{"type":"GROUP","title":"Family","memberIds":["amina","salma"]}',
      ],
      ['PATCH', '/api/v1/conversations/c%201/members', '{"add":["karim"]}'],
      ['PATCH', '/api/v1/conversations/c%201/members/a%2Fb', '{"role":"ADMIN"}'],
    ])
  })

  it('asks for a summary, after a seq when given (5.2)', async () => {
    const result = { summary: 'hi', messageCount: 2, fromSeq: 4, toSeq: 5 }
    const fetchImpl = vi.fn().mockImplementation(async () => json(result))
    const api = restApi('', tokens, fetchImpl)

    expect(await api.summarise('c1', 3)).toEqual(result)
    await api.summarise('c1', 0)
    await api.summarise('c1')
    expect(fetchImpl.mock.calls.map((c) => c[0])).toEqual([
      '/api/v1/conversations/c1/summary?afterSeq=3',
      '/api/v1/conversations/c1/summary?afterSeq=0',
      '/api/v1/conversations/c1/summary',
    ])
    expect(fetchImpl.mock.calls[0][1]).toMatchObject({ method: 'POST' })
  })
})
