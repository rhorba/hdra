import { MAX_CONVERSATIONS, type ConversationView, type HdraApi } from './api'
import type { HdraDb } from './db'

/** After a failed refresh, `ensure` waits this long before asking again (no GET storm while the API is down). */
export const REFRESH_BACKOFF_MS = 10_000

/**
 * Story 3.3: keeps the `conversations` table in step with GET /conversations. Refreshed on every connect, when a
 * message arrives for a conversation the table lacks, and after starting one. One request at a time; asks made
 * meanwhile share a single follow-up.
 */
export class ConversationsRepo {
  private readonly db: HdraDb
  private readonly api: HdraApi
  private readonly now: () => number
  private running: Promise<void> | null = null
  private again = false
  private failedAt = Number.NEGATIVE_INFINITY
  /** Ids a refresh did not return: not asked about again this session (we are no longer a member). */
  private readonly absent = new Set<string>()

  constructor(db: HdraDb, api: HdraApi, now: () => number = Date.now) {
    this.db = db
    this.api = api
    this.now = now
  }

  refresh(): Promise<void> {
    if (this.running) {
      this.again = true
      return this.running
    }
    this.running = this.run()
      .catch((error: unknown) => {
        this.failedAt = this.now()
        throw error
      })
      .finally(() => {
        this.running = null
      })
    return this.running
  }

  /** Refreshes once if the conversation is not in the table yet (not while backing off after a failure). */
  async ensure(conversationId: string): Promise<void> {
    if (this.absent.has(conversationId) || (await this.db.conversations.get(conversationId))) return
    if (this.now() - this.failedAt < REFRESH_BACKOFF_MS) return
    await this.refresh()
    if (!(await this.db.conversations.get(conversationId))) this.absent.add(conversationId)
  }

  async startDirect(peerId: string): Promise<ConversationView> {
    const conversation = await this.api.startDirect(peerId)
    this.absent.delete(conversation.id)
    await this.db.conversations.put(conversation)
    return conversation
  }

  /**
   * Story 5.2: a group admin switches AI summaries; the stored row takes the server's answer. A list refresh already
   * in flight may have been answered before the change, so one more refresh follows it and has the last word.
   */
  async setSummaryEnabled(conversationId: string, enabled: boolean): Promise<ConversationView> {
    const conversation = await this.api.setSummaryEnabled(conversationId, enabled)
    await this.db.conversations.put(conversation)
    if (this.running) void this.refresh().catch(() => undefined)
    return conversation
  }

  private async run(): Promise<void> {
    do {
      this.again = false
      // Only rows that existed before the request can be stale: one startDirect wrote meanwhile is kept.
      const before = await this.db.conversations.toCollection().primaryKeys()
      const list = await this.api.conversations()
      await this.db.transaction('rw', this.db.conversations, async () => {
        await this.db.conversations.bulkPut(list)
        // A full answer lists every conversation we are in: drop the ones we left or were removed from.
        if (list.length < MAX_CONVERSATIONS) {
          const ids = new Set(list.map((c) => c.id))
          await this.db.conversations.bulkDelete(before.filter((id) => !ids.has(id)))
        }
      })
      for (const c of list) this.absent.delete(c.id)
    } while (this.again)
  }
}
