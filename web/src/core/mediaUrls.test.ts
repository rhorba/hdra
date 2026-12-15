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

  it('forget drops both variants of one image, so a deleted photo leaves no URL behind (4.4)', async () => {
    let n = 0
    const api = { mediaUrl: vi.fn(async () => ({ url: `u${++n}`, expiresAt: 600_000 })) }
    const urls = new MediaUrls(api, () => 0)
    await urls.get('c', 'm', 'thumb')
    await urls.get('c', 'm', 'full')
    await urls.get('c', 'other', 'thumb')

    urls.forget('c', 'm')

    expect(await urls.get('c', 'other', 'thumb')).toBe('u3')
    expect(await urls.get('c', 'm', 'thumb')).toBe('u4')
    expect(api.mediaUrl).toHaveBeenCalledTimes(4)
  })

  it('a request in flight when forget() runs is not cached when it answers (4.4)', async () => {
    let release!: () => void
    const gate = new Promise<void>((r) => (release = r))
    let n = 0
    const api = {
      mediaUrl: vi.fn(async () => {
        const url = `u${++n}`
        if (n === 1) await gate
        return { url, expiresAt: 600_000 }
      }),
    }
    const urls = new MediaUrls(api, () => 0)
    const first = urls.get('c', 'm', 'thumb')
    await Promise.resolve()

    urls.forget('c', 'm')
    // A new ask after forget starts its own request, which the old one must not disturb.
    const second = urls.get('c', 'm', 'thumb')
    release()
    expect(await first).toBe('u1')
    expect(await second).toBe('u2')

    expect(await urls.get('c', 'm', 'thumb')).toBe('u2')
    expect(api.mediaUrl).toHaveBeenCalledTimes(2)
  })
})
