import type { HdraClient } from '../core/hdraClient'
import { conversationSummaries } from './queries'
import { useLiveQuery } from './useLiveQuery'

export interface ConversationListProps {
  client: HdraClient
  selectedId: string | null
  onSelect: (conversationId: string) => void
  onNewChat: () => void
}

/** UX principle: unread counts come from the read cursors, so every device shows the same. */
export function ConversationList({
  client,
  selectedId,
  onSelect,
  onNewChat,
}: ConversationListProps) {
  const live = useLiveQuery(
    () => conversationSummaries(client.db, client.me),
    `${client.db.name}:summaries`,
  )
  const rows = live.state === 'ready' ? live.value : undefined

  return (
    <nav aria-label="Conversations" className="flex min-h-0 flex-1 flex-col bg-panel">
      <div className="flex items-center justify-between border-b border-black/10 px-3 py-2">
        <h2 className="font-semibold">Chats</h2>
        <button
          type="button"
          onClick={onNewChat}
          className="rounded bg-accent px-3 py-1 text-sm font-medium text-white"
        >
          Start a chat
        </button>
      </div>
      {rows?.length === 0 && <p className="p-4 text-muted">No conversations yet.</p>}
      {live.state === 'failed' && (
        <p role="alert" className="p-4 text-muted">
          Conversations could not be loaded. Reload the page.
        </p>
      )}
      <ul className="flex-1 overflow-y-auto">
        {rows?.map((row) => (
          <li key={row.conversation.id}>
            <button
              type="button"
              onClick={() => onSelect(row.conversation.id)}
              aria-current={row.conversation.id === selectedId ? 'true' : undefined}
              className="flex w-full items-center gap-3 border-b border-black/5 px-3 py-2 text-left aria-[current=true]:bg-bg"
            >
              <span className="min-w-0 flex-1">
                <span className="block truncate font-medium">{row.title}</span>
                <span className="block truncate text-[13px] text-muted">{row.preview}</span>
              </span>
              {row.unread > 0 && (
                <span className="rounded-full bg-accent px-2 py-0.5 text-xs font-semibold text-white tabular-nums">
                  {row.unread}
                  <span className="sr-only"> unread</span>
                </span>
              )}
            </button>
          </li>
        ))}
      </ul>
    </nav>
  )
}
