import { describe, expect, it, vi } from 'vitest'
import { MediaUrls, URL_MARGIN_MS } from './mediaUrls'

describe('MediaUrls', () => {
  it('shares one request per image and variant, and reuses the URL until near expiry', async () => {
    let now = 0
    let n = 0
    const api = {
      mediaUrl: vi.fn(async () => ({ url: `u${++n}`, expiresAt: 600_000 })),
    }
    const urls = new MediaUrls(api, () => now)

    const [a, b] = await Promise.all([urls.get('c', 'm', 'thumb'), urls.get('c', 'm', 'thumb')])
    expect([a, b]).toEqual(['u1', 'u1'])
    expect(await urls.get('c', 'm', 'full')).toBe('u2')
    expect(api.mediaUrl).toHaveBeenCalledTimes(2)

    now = 600_000 - URL_MARGIN_MS - 1
    expect(await urls.get('c', 'm', 'thumb')).toBe('u1')
    now = 600_000 - URL_MARGIN_MS
    expect(await urls.get('c', 'm', 'thumb')).toBe('u3')

    urls.clear()
    expect(await urls.get('c', 'm', 'full')).toBe('u4')
  })

  it('a failed request is not kept: the next ask tries again', async () => {
    const api = {
      mediaUrl: vi
        .fn()
        .mockRejectedValueOnce(new Error('404'))
        .mockResolvedValue({ url: 'ok', expiresAt: Date.now() + 600_000 }),
    }
    const urls = new MediaUrls(api)
    await expect(urls.get('c', 'm', 'full')).rejects.toThrow('404')
    expect(await urls.get('c', 'm', 'full')).toBe('ok')
  })

  it('an answer arriving after clear is not kept', async () => {
    let answer: (u: { url: string; expiresAt: number }) => void = () => undefined
    const api = {
      mediaUrl: vi
        .fn()
        .mockImplementationOnce(() => new Promise((r) => (answer = r)))
        .mockResolvedValue({ url: 'fresh', expiresAt: Date.now() + 600_000 }),
    }
    const urls = new MediaUrls(api)
    const early = urls.get('c', 'm', 'full')
    urls.clear()
    answer({ url: 'stale', expiresAt: Date.now() + 600_000 })
    expect(await early).toBe('stale')
    expect(await urls.get('c', 'm', 'full')).toBe('fresh')
  })
})
