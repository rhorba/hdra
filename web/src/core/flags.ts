import type { HdraApi } from './api'

/** Story 5.2: the catch-up summary's flag (server: SummaryService.FLAG). */
export const AI_SUMMARY = 'ai-summary'

/**
 * Story 5.1: the feature flags on for me, from GET /api/v1/flags after every authenticated connect. Until an answer
 * comes, and after a failed one, no flag is on: a flagged feature stays hidden and nothing else waits for it.
 */
export class FeatureFlags {
  private readonly api: Pick<HdraApi, 'flags'>
  private on: ReadonlySet<string> = new Set()
  /** Numbers each request: only the latest one's answer counts (an older one may land after it). */
  private requests = 0
  private readonly listeners = new Set<() => void>()

  constructor(api: Pick<HdraApi, 'flags'>) {
    this.api = api
  }

  has(name: string): boolean {
    return this.on.has(name)
  }

  /** Never rejects. */
  async refresh(): Promise<void> {
    const request = ++this.requests
    let next: ReadonlySet<string>
    try {
      next = new Set(await this.api.flags())
    } catch {
      next = new Set()
    }
    if (request !== this.requests) return
    if (next.size === this.on.size && [...next].every((name) => this.on.has(name))) return
    this.on = next
    for (const listener of [...this.listeners]) listener()
  }

  onChange(listener: () => void): () => void {
    this.listeners.add(listener)
    return () => this.listeners.delete(listener)
  }
}
