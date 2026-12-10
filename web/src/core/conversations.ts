import { MAX_CONVERSATIONS, type ConversationView, type HdraApi } from './api'
import type { HdraDb } from './db'

/**
 * Story 3.3: keeps the `conversations` table in step with GET /conversations. Refreshed on every connect, when a
 * message arrives for a conversation the table lacks, and after starting one. One request at a time; asks made
 * meanwhile share a single follow-up.
 */
export class ConversationsRepo {
  private readonly db: HdraDb
  private readonly api: HdraApi
  private running: Promise<void> | null = null
  private again = false
  /** Ids a refresh did not return: not asked about again this session (we are no longer a member). */
  private readonly absent = new Set<string>()

  constructor(db: HdraDb, api: HdraApi) {
    this.db = db
    this.api = api
  }

  refresh(): Promise<void> {
    if (this.running) {
      this.again = true
      return this.running
    }
    this.running = this.run().finally(() => {
      this.running = null
    })
    return this.running
  }

  /** Refreshes once if the conversation is not in the table yet. */
  async ensure(conversationId: string): Promise<void> {
    if (this.absent.has(conversationId) || (await this.db.conversations.get(conversationId))) return
    await this.refresh()
    if (!(await this.db.conversations.get(conversationId))) this.absent.add(conversationId)
  }

  async startDirect(peerId: string): Promise<ConversationView> {
    const conversation = await this.api.startDirect(peerId)
    this.absent.delete(conversation.id)
    await this.db.conversations.put(conversation)
    return conversation
  }

  private async run(): Promise<void> {
    do {
      this.again = false
      const list = await this.api.conversations()
      await this.db.transaction('rw', this.db.conversations, async () => {
        await this.db.conversations.bulkPut(list)
        // A full answer lists every conversation we are in: drop the ones we left or were removed from.
        if (list.length < MAX_CONVERSATIONS) {
          const ids = new Set(list.map((c) => c.id))
          const stale = (await this.db.conversations.toCollection().primaryKeys()).filter(
            (id) => !ids.has(id),
          )
          await this.db.conversations.bulkDelete(stale)
        }
      })
      for (const c of list) this.absent.delete(c.id)
    } while (this.again)
  }
}
