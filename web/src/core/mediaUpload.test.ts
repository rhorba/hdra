import { describe, expect, it, vi } from 'vitest'
import type { UploadTarget } from './api'
import { ImageError } from './imageEncode'
import { ImageUploads, UploadError, xhrPut, type PutFn, type XhrLike } from './mediaUpload'
import { FakeApi } from '../test/fakes'

const target: UploadTarget = {
  mediaId: 'm1',
  uploadUrl: 'https://s3.test/up?sig=secret',
  method: 'PUT',
  headers: { 'Content-Type': 'image/jpeg' },
  expiresAt: 0,
}

class FakeXhr implements XhrLike {
  opened: [string, string] | null = null
  headers: Record<string, string> = {}
  body: Blob | null = null
  status = 0
  upload: XhrLike['upload'] = { onprogress: null }
  onload: XhrLike['onload'] = null
  onerror: XhrLike['onerror'] = null
  onabort: XhrLike['onabort'] = null
  open(method: string, url: string) {
    this.opened = [method, url]
  }
  setRequestHeader(name: string, value: string) {
    this.headers[name] = value
  }
  send(body: Blob) {
    this.body = body
  }
}

describe('xhrPut', () => {
  it('PUTs the bytes with the signed headers and reports progress', async () => {
    const xhr = new FakeXhr()
    const progress: number[] = []
    const body = new Blob(['jpeg'])
    const done = xhrPut(() => xhr)(target, body, (p) => progress.push(p))

    expect(xhr.opened).toEqual(['PUT', target.uploadUrl])
    expect(xhr.headers).toEqual({ 'Content-Type': 'image/jpeg' })
    expect(xhr.body).toBe(body)
    xhr.upload.onprogress?.(
      new ProgressEvent('progress', { loaded: 2, total: 4, lengthComputable: true }),
    )
    xhr.upload.onprogress?.(new ProgressEvent('progress'))
    xhr.status = 200
    xhr.onload?.(new ProgressEvent('load'))

    await done
    expect(progress).toEqual([0.5])
  })

  it('rejects a refused, failed or aborted upload without the URL in the message', async () => {
    for (const end of ['403', 'error', 'abort'] as const) {
      const xhr = new FakeXhr()
      const done = xhrPut(() => xhr)(target, new Blob(['x']), () => undefined)
      if (end === '403') {
        xhr.status = 403
        xhr.onload?.(new ProgressEvent('load'))
      } else if (end === 'error') xhr.onerror?.(new ProgressEvent('error'))
      else xhr.onabort?.(new ProgressEvent('abort'))
      const error = await done.catch((e: unknown) => e)
      expect(error).toBeInstanceOf(UploadError)
      expect((error as Error).message).not.toContain('secret')
    }
  })
})

function setup(put: PutFn = async (_t, _b, onProgress) => onProgress(1)) {
  const api = new FakeApi()
  let id = 0
  const outbox = {
    nextId: () => `c${++id}`,
    enqueueImage: vi.fn().mockResolvedValue(undefined),
  }
  const urls = { create: vi.fn(() => 'blob:preview'), revoke: vi.fn() }
  const encode = vi.fn().mockResolvedValue({ blob: new Blob(['jpeg']), w: 800, h: 600 })
  const uploads = new ImageUploads({ api, outbox, encode, put, urls, now: () => 7, lingerMs: 0 })
  const changes = vi.fn()
  uploads.onChange(changes)
  return { api, outbox, urls, encode, uploads, changes }
}

describe('ImageUploads', () => {
  it('encodes, presigns a JPEG, uploads, then queues the IMAGE send under the upload id', async () => {
    const { api, outbox, uploads } = setup()
    const states: Array<string | undefined> = []
    uploads.onChange(() => states.push(uploads.list('conv')[0]?.state))

    const upload = await uploads.send('conv', new Blob(['raw'], { type: 'image/png' }))
    expect(upload).toMatchObject({
      id: 'c1',
      conversationId: 'conv',
      preview: 'blob:preview',
      state: 'uploading',
    })

    await vi.waitFor(() => expect(outbox.enqueueImage).toHaveBeenCalled())
    expect(api.presigns).toEqual([{ conversationId: 'conv', mime: 'image/jpeg', size: 4 }])
    expect(outbox.enqueueImage).toHaveBeenCalledWith(
      'conv',
      { id: 'm1', mime: 'image/jpeg', size: 4, w: 800, h: 600 },
      'c1',
    )
    // Kept as sent for a moment, so the list has no gap before the outbox row shows; then forgotten.
    await vi.waitFor(() => expect(uploads.list('conv')).toEqual([]))
    expect(states).toEqual(['uploading', 'uploading', 'uploading', 'sent', undefined])
    expect(uploads.previewOf('m1')).toBe('blob:preview')
  })

  it('shows progress while uploading, per conversation, oldest first', async () => {
    let finish: () => void = () => undefined
    const { uploads } = setup(
      (_t, _b, onProgress) =>
        new Promise((resolve) => {
          onProgress(0.4)
          finish = resolve
        }),
    )
    await uploads.send('conv', new Blob(['a']))
    await uploads.send('other', new Blob(['b']))

    await vi.waitFor(() => expect(uploads.list('conv')[0]?.progress).toBe(0.4))
    expect(uploads.list('conv')).toHaveLength(1)
    expect(uploads.list('other')[0].id).toBe('c2')
    finish()
  })

  it('a photo that cannot be encoded rejects and leaves nothing behind', async () => {
    const { encode, uploads, changes } = setup()
    encode.mockRejectedValueOnce(new ImageError('Only photos can be sent.'))

    await expect(uploads.send('conv', new Blob(['x']))).rejects.toThrow(ImageError)
    expect(uploads.list('conv')).toEqual([])
    expect(changes).not.toHaveBeenCalled()
  })

  it('a failed upload shows as failed; retry presigns again with the same id; dismiss frees the preview', async () => {
    const put = vi.fn<PutFn>().mockRejectedValueOnce(new UploadError('Upload failed'))
    put.mockResolvedValue(undefined)
    const { api, outbox, urls, uploads } = setup(put)

    await uploads.send('conv', new Blob(['x']))
    await vi.waitFor(() => expect(uploads.list('conv')[0]?.state).toBe('failed'))

    uploads.retry('c1')
    await vi.waitFor(() => expect(outbox.enqueueImage).toHaveBeenCalled())
    expect(api.presigns).toHaveLength(2)
    expect(outbox.enqueueImage.mock.calls[0][2]).toBe('c1')

    put.mockRejectedValueOnce(new UploadError('Upload failed'))
    await uploads.send('conv', new Blob(['y']))
    await vi.waitFor(() => expect(uploads.list('conv')[0]?.state).toBe('failed'))
    uploads.dismiss('c2')
    expect(uploads.list('conv')).toEqual([])
    expect(urls.revoke).toHaveBeenCalledWith('blob:preview')
  })

  it('retry and dismiss ignore an upload still running or unknown', async () => {
    const { api, urls, uploads } = setup(() => new Promise(() => undefined))
    await uploads.send('conv', new Blob(['x']))
    uploads.retry('c1')
    uploads.dismiss('c1')
    uploads.retry('nope')
    uploads.dismiss('nope')
    await vi.waitFor(() => expect(api.presigns).toHaveLength(1))
    expect(uploads.list('conv')).toHaveLength(1)
    expect(urls.revoke).not.toHaveBeenCalled()
  })

  it('a failed presign also shows as failed', async () => {
    const { api, uploads } = setup()
    api.failNext = new Error('400')
    await uploads.send('conv', new Blob(['x']))
    await vi.waitFor(() => expect(uploads.list('conv')[0]?.state).toBe('failed'))
  })

  it('stop forgets uploads and previews, and an upload finishing afterwards queues nothing', async () => {
    let finish: () => void = () => undefined
    const put = vi.fn<PutFn>(
      () =>
        new Promise((resolve) => {
          finish = resolve
        }),
    )
    const { outbox, urls, uploads } = setup(put)
    await uploads.send('conv', new Blob(['x']))
    await vi.waitFor(() => expect(put).toHaveBeenCalled())

    uploads.stop()
    finish()
    await new Promise((r) => setTimeout(r, 10))

    expect(outbox.enqueueImage).not.toHaveBeenCalled()
    expect(urls.revoke).toHaveBeenCalledWith('blob:preview')
    expect(uploads.list('conv')).toEqual([])
  })
})
