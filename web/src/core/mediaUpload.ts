import type { HdraApi, UploadTarget } from './api'
import { encodeImage, type EncodedImage } from './imageEncode'
import type { OutboxQueue } from './outbox'

/** The image's bytes go straight to the store; `onProgress` gets the fraction sent, 0 to 1. */
export type PutFn = (
  target: UploadTarget,
  body: Blob,
  onProgress: (fraction: number) => void,
  signal?: AbortSignal,
) => Promise<void>

/** A PUT taking longer is given up (5 MB at ~30 KB/s): a stalled link must end in "retry", not spin forever. */
export const UPLOAD_TIMEOUT_MS = 180_000
/** Local previews kept after sending; older ones are released and the bubble loads from the server instead. */
export const MAX_PREVIEWS = 20

/** Minimal XMLHttpRequest surface (fetch has no upload progress). */
export interface XhrLike {
  open(method: string, url: string): void
  setRequestHeader(name: string, value: string): void
  send(body: Blob): void
  status: number
  upload: { onprogress: ((event: ProgressEvent) => void) | null }
  onload: ((event: ProgressEvent) => void) | null
  onerror: ((event: ProgressEvent) => void) | null
  onabort: ((event: ProgressEvent) => void) | null
  ontimeout: ((event: ProgressEvent) => void) | null
  timeout: number
  abort(): void
}

/** A failed upload; the message never carries the URL (a bearer credential). */
export class UploadError extends Error {}

export function xhrPut(createXhr: () => XhrLike = () => new XMLHttpRequest()): PutFn {
  return (target, body, onProgress, signal) =>
    new Promise((resolve, reject) => {
      const xhr = createXhr()
      xhr.open(target.method, target.uploadUrl)
      xhr.timeout = UPLOAD_TIMEOUT_MS
      // Signed headers: sent exactly as presign gave them. Content-Length is the browser's and equals body.size.
      for (const [name, value] of Object.entries(target.headers)) xhr.setRequestHeader(name, value)
      xhr.upload.onprogress = (e) => {
        if (e.lengthComputable && e.total > 0) onProgress(e.loaded / e.total)
      }
      xhr.onload = () =>
        xhr.status >= 200 && xhr.status < 300
          ? resolve()
          : reject(new UploadError(`Upload refused: ${xhr.status}`))
      xhr.onerror = () => reject(new UploadError('Upload failed'))
      xhr.onabort = () => reject(new UploadError('Upload cancelled'))
      xhr.ontimeout = () => reject(new UploadError('Upload timed out'))
      signal?.addEventListener('abort', () => xhr.abort(), { once: true })
      xhr.send(body)
    })
}

/** An image on its way: shown as a pending bubble from a local preview until the outbox takes it over. */
export interface Upload {
  /** Also the message's clientMsgId once it is queued. */
  id: string
  conversationId: string
  /** An object URL of the encoded image; local to this tab. */
  preview: string
  w: number
  h: number
  /** 0 to 1 */
  progress: number
  /** `sent`: queued in the outbox; kept briefly so the bubble has no gap before the outbox row shows. */
  state: 'uploading' | 'failed' | 'sent'
  createdAt: number
}

export interface ObjectUrls {
  create(blob: Blob): string
  revoke(url: string): void
}

export interface ImageUploadsDeps {
  api: Pick<HdraApi, 'presign'>
  outbox: Pick<OutboxQueue, 'enqueueImage' | 'nextId'>
  encode?: (file: Blob) => Promise<EncodedImage>
  put?: PutFn
  urls?: ObjectUrls
  now?: () => number
  /** How long a sent upload is kept after it is queued. */
  lingerMs?: number
}

const MIME = 'image/jpeg'

/**
 * Story 4.1: encode → presign → PUT with progress → queue the IMAGE send. Uploads live in memory only: a reload drops
 * one that has not finished (no offline image outbox, YAGNI). Once uploaded, the send frame goes through the outbox and
 * is retried like a text; the preview stays known by media id, so the sender's bubble never flickers to a download.
 */
export class ImageUploads {
  private readonly api: ImageUploadsDeps['api']
  private readonly outbox: ImageUploadsDeps['outbox']
  private readonly encode: (file: Blob) => Promise<EncodedImage>
  private readonly put: PutFn
  private readonly urls: ObjectUrls
  private readonly now: () => number
  private readonly lingerMs: number
  private readonly uploads = new Map<string, { upload: Upload; blob: Blob }>()
  /** media id → object URL, oldest first (a Map keeps insertion order). */
  private readonly previews = new Map<string, string>()
  private readonly running = new Map<string, AbortController>()
  private readonly listeners = new Set<() => void>()
  private changes = 0

  constructor(deps: ImageUploadsDeps) {
    this.api = deps.api
    this.outbox = deps.outbox
    this.encode = deps.encode ?? ((file) => encodeImage(file))
    this.put = deps.put ?? xhrPut()
    this.urls = deps.urls ?? {
      create: (blob) => URL.createObjectURL(blob),
      revoke: (url) => URL.revokeObjectURL(url),
    }
    this.now = deps.now ?? Date.now
    this.lingerMs = deps.lingerMs ?? 5_000
  }

  onChange(listener: () => void): () => void {
    this.listeners.add(listener)
    return () => this.listeners.delete(listener)
  }

  /** Bumped on every change: a cheap snapshot for useSyncExternalStore. */
  get version(): number {
    return this.changes
  }

  /** The uploads of one conversation, oldest first. */
  list(conversationId: string): Upload[] {
    return [...this.uploads.values()]
      .map((u) => u.upload)
      .filter((u) => u.conversationId === conversationId)
      .sort((a, b) => a.createdAt - b.createdAt)
  }

  /** A local preview for an image this tab sent, by media id. */
  previewOf(mediaId: string): string | undefined {
    return this.previews.get(mediaId)
  }

  /**
   * Encodes and starts the upload. Rejects with an ImageError when the photo cannot be sent at all (nothing to show
   * yet); an upload failure afterwards shows as a failed bubble instead, with retry.
   */
  async send(conversationId: string, file: Blob): Promise<Upload> {
    const { blob, w, h } = await this.encode(file)
    const upload: Upload = {
      id: this.outbox.nextId(),
      conversationId,
      preview: this.urls.create(blob),
      w,
      h,
      progress: 0,
      state: 'uploading',
      createdAt: this.now(),
    }
    this.uploads.set(upload.id, { upload, blob })
    this.emit()
    void this.run(upload.id)
    return upload
  }

  /** "Not sent, tap to retry" for a failed upload: a new presign (the old URL may have expired), same message id. */
  retry(id: string): void {
    const held = this.uploads.get(id)
    if (!held || held.upload.state !== 'failed') return
    void this.run(id)
  }

  /** Drops a failed upload and its preview. */
  dismiss(id: string): void {
    const held = this.uploads.get(id)
    if (!held || held.upload.state !== 'failed') return
    this.uploads.delete(id)
    this.urls.revoke(held.upload.preview)
    this.emit()
  }

  /** Story 4.4: the photo was deleted for everyone; release its local preview. */
  forgetPreview(mediaId: string): void {
    const url = this.previews.get(mediaId)
    if (url === undefined) return
    this.previews.delete(mediaId)
    this.urls.revoke(url)
  }

  /** Signing out: forget every preview. */
  stop(): void {
    for (const controller of this.running.values()) controller.abort()
    this.running.clear()
    for (const { upload } of this.uploads.values()) this.urls.revoke(upload.preview)
    for (const url of this.previews.values()) this.urls.revoke(url)
    this.uploads.clear()
    this.previews.clear()
    this.listeners.clear()
  }

  private async run(id: string): Promise<void> {
    const held = this.uploads.get(id)
    if (!held) return
    const { blob } = held
    const controller = new AbortController()
    this.running.set(id, controller)
    this.update(id, { state: 'uploading', progress: 0 })
    let mediaId: string | null = null
    try {
      const target = await this.api.presign(held.upload.conversationId, MIME, blob.size)
      await this.put(target, blob, (progress) => this.update(id, { progress }), controller.signal)
      if (!this.uploads.has(id)) return // signed out meanwhile
      const { conversationId, preview, w, h } = held.upload
      mediaId = target.mediaId
      // Known before the outbox row renders, so the queued bubble shows the local copy at once.
      this.previews.set(mediaId, preview)
      await this.outbox.enqueueImage(
        conversationId,
        { id: mediaId, mime: MIME, size: blob.size, w, h },
        id,
      )
      this.trimPreviews()
      // The list shows the queued (then stored) message over this one by id; forget it once that has rendered.
      this.update(id, { state: 'sent', progress: 1 })
      setTimeout(() => {
        if (this.uploads.get(id)?.upload.state !== 'sent') return
        this.uploads.delete(id)
        this.emit()
      }, this.lingerMs)
    } catch {
      // Not queued: a retry presigns a new media id, so this one's preview entry would never be used.
      if (mediaId) this.previews.delete(mediaId)
      this.update(id, { state: 'failed' })
    } finally {
      this.running.delete(id)
    }
  }

  /** Releases the oldest previews past the cap; their bubbles fall back to the server's thumbnail. */
  private trimPreviews(): void {
    for (const [mediaId, url] of this.previews) {
      if (this.previews.size <= MAX_PREVIEWS) return
      this.previews.delete(mediaId)
      this.urls.revoke(url)
    }
  }

  private update(id: string, change: Partial<Pick<Upload, 'progress' | 'state'>>): void {
    const held = this.uploads.get(id)
    if (!held) return
    held.upload = { ...held.upload, ...change }
    this.emit()
  }

  private emit(): void {
    this.changes++
    for (const listener of this.listeners) listener()
  }
}
