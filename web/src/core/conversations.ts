import { MAX_CONVERSATIONS, type ConversationView, type HdraApi, type MemberChange } from './api'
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
  /** The ids in the last list the server gave. */
  private listed: ReadonlySet<string> = new Set()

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
   * Story 5.2: a group admin switches AI summaries. As for every group change, the stored row takes the server's
   * answer; a list refresh already in flight may have been answered before the change, so one more follows it and has
   * the last word.
   */
  setSummaryEnabled(conversationId: string, enabled: boolean): Promise<ConversationView> {
    return this.changeOf(this.api.setSummaryEnabled(conversationId, enabled))
  }

  /** Story 7.1. */
  async createGroup(title: string, memberIds: string[]): Promise<ConversationView> {
    const group = await this.changeOf(this.api.createGroup(title, memberIds))
    this.absent.delete(group.id)
    return group
  }

  /** Story 7.1: add or remove others; to leave, see {@link leave}. */
  changeMembers(conversationId: string, change: MemberChange): Promise<ConversationView> {
    return this.changeOf(this.api.changeMembers(conversationId, change))
  }

  /** Story 7.1. */
  makeAdmin(conversationId: string, userId: string): Promise<ConversationView> {
    return this.changeOf(this.api.makeAdmin(conversationId, userId))
  }

  /** Story 7.1: the answer is the group without me, so the row goes. */
  async leave(conversationId: string, me: string): Promise<void> {
    await this.api.changeMembers(conversationId, { remove: [me] })
    await this.db.conversations.delete(conversationId)
    if (this.running) void this.refresh().catch(() => undefined)
  }

  /**
   * Story 7.1: the server says this group changed. The change makes it one of the most recent, so a list without it
   * means I am no longer in it, even when the list is a full page.
   */
  async changed(conversationId: string): Promise<void> {
    await this.refresh()
    if (!this.listed.has(conversationId)) await this.db.conversations.delete(conversationId)
  }

  private async changeOf(answer: Promise<ConversationView>): Promise<ConversationView> {
    const conversation = await answer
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
      const ids = new Set(list.map((c) => c.id))
      this.listed = ids
      await this.db.transaction('rw', this.db.conversations, async () => {
        await this.db.conversations.bulkPut(list)
        // A full answer lists every conversation we are in: drop the ones we left or were removed from.
        if (list.length < MAX_CONVERSATIONS) {
          await this.db.conversations.bulkDelete(before.filter((id) => !ids.has(id)))
        }
      })
      for (const c of list) this.absent.delete(c.id)
    } while (this.again)
  }
}
