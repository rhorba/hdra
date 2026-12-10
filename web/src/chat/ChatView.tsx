import { useEffect, useRef } from 'react'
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
  /** Move focus to the heading on open (after the Start-a-chat dialog closes, its opener may be hidden). */
  focusOnOpen?: boolean
}

/**
 * One open conversation. While it is open and the tab is visible, what is held counts as read: READ is marked
 * whenever the gap-free cursor moves, including when a gap below the newest message fills (3.3 review).
 */
export function ChatView({ client, conversationId, onBack, focusOnOpen = false }: ChatViewProps) {
  const live = useLiveQuery(
    () => chatData(client.db, conversationId),
    `${client.db.name}:${conversationId}`,
  )
  const data = live.state === 'ready' ? live.value : undefined
  const cursor = data?.cursor ?? 0
  const heading = useRef<HTMLHeadingElement>(null)

  useEffect(() => {
    if (focusOnOpen) heading.current?.focus()
  }, [focusOnOpen])

  useEffect(() => {
    const mark = () => {
      if (document.visibilityState === 'visible') void client.markRead(conversationId)
    }
    mark()
    document.addEventListener('visibilitychange', mark)
    return () => document.removeEventListener('visibilitychange', mark)
  }, [client, conversationId, cursor])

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
        <h2 ref={heading} tabIndex={-1} className="truncate font-semibold outline-none">
          {title}
        </h2>
      </header>
      {live.state === 'failed' && (
        <p role="alert" className="m-auto text-muted">
          Messages could not be loaded. Reload the page.
        </p>
      )}
      {data && (
        <MessageList data={data} me={client.me} onRetry={(id) => void client.outbox.retry(id)} />
      )}
      <Composer onSend={(body) => client.send(conversationId, body)} />
    </section>
  )
}
