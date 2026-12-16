import type { HdraApi, MediaUrl, MediaVariant } from './api'

/** A URL this close to expiry is fetched again, so an image never starts loading on a link about to die. */
export const URL_MARGIN_MS = 60_000

/**
 * Story 4.1: short-lived GET URLs for images, kept in memory only (they are bearer credentials: never in IndexedDB,
 * never logged). Concurrent asks for the same image share one request.
 */
export class MediaUrls {
  private readonly api: Pick<HdraApi, 'mediaUrl'>
  private readonly now: () => number
  private readonly held = new Map<string, MediaUrl>()
  private readonly inFlight = new Map<string, Promise<MediaUrl>>()

  constructor(api: Pick<HdraApi, 'mediaUrl'>, now: () => number = Date.now) {
    this.api = api
    this.now = now
  }

  async get(conversationId: string, mediaId: string, variant: MediaVariant): Promise<string> {
    const key = `${conversationId}/${mediaId}/${variant}`
    const held = this.held.get(key)
    if (held && held.expiresAt - this.now() > URL_MARGIN_MS) return held.url
    let flight = this.inFlight.get(key)
    if (!flight) {
      // Kept only while it is still the request on record: clear() and forget() take it off.
      const current = (): boolean => this.inFlight.get(key) === mine
      const mine: Promise<MediaUrl> = this.api
        .mediaUrl(conversationId, mediaId, variant)
        .then((url) => {
          if (current()) this.held.set(key, url)
          return url
        })
        .finally(() => {
          if (current()) this.inFlight.delete(key)
        })
      this.inFlight.set(key, mine)
      flight = mine
    }
    return (await flight).url
  }

  /** Story 4.4: the image was deleted; drop its URLs (both variants) so nothing keeps a credential to it. */
  forget(conversationId: string, mediaId: string): void {
    for (const variant of ['full', 'thumb'] as const) {
      const key = `${conversationId}/${mediaId}/${variant}`
      this.held.delete(key)
      this.inFlight.delete(key)
    }
  }

  clear(): void {
    this.held.clear()
    this.inFlight.clear()
  }
}
