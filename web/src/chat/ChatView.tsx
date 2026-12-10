import { useEffect } from 'react'
import type { HdraClient } from '../core/hdraClient'
import { conversationTitle } from '../core/views'
import { Composer } from './Composer'
import { MessageList } from './MessageList'
import { chatData } from './queries'
import { useLiveQuery } from './useLiveQuery'

export interface ChatViewProps {
  client: HdraClient
  conversationId: string
  onBack: () => void
}

/** One open conversation. While it is open and the tab is visible, everything held counts as read (story 3.3). */
export function ChatView({ client, conversationId, onBack }: ChatViewProps) {
  const data = useLiveQuery(() => chatData(client.db, conversationId), conversationId)
  const newest = data?.messages.at(-1)?.seq ?? 0

  useEffect(() => {
    const mark = () => {
      if (document.visibilityState === 'visible') client.markRead(conversationId)
    }
    mark()
    document.addEventListener('visibilitychange', mark)
    return () => document.removeEventListener('visibilitychange', mark)
  }, [client, conversationId, newest])

  const title = data?.conversation ? conversationTitle(data.conversation, client.me) : ''

  return (
    <section aria-label={title || 'Conversation'} className="flex min-h-0 flex-1 flex-col">
      <header className="flex items-center gap-2 border-b border-black/10 bg-panel px-3 py-2">
        <button
          type="button"
          onClick={onBack}
          className="rounded px-2 py-1 md:hidden"
          aria-label="Back to conversations"
        >
          ←
        </button>
        <h2 className="truncate font-semibold">{title}</h2>
      </header>
      {data && (
        <MessageList data={data} me={client.me} onRetry={(id) => void client.outbox.retry(id)} />
      )}
      <Composer onSend={(body) => client.send(conversationId, body)} />
    </section>
  )
}
