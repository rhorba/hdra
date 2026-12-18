import { useEffect, useMemo, useRef, useState, useSyncExternalStore } from 'react'
import { AI_SUMMARY } from '../core/flags'
import type { HdraClient } from '../core/hdraClient'
import { conversationTitle, offersCatchUp, unreadSince } from '../core/views'
import { AiSummarySetting } from './AiSummarySetting'
import { CatchUp } from './CatchUp'
import { Composer } from './Composer'
import type { MediaSource } from './ImageBubble'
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
  const aiFlag = useSyncExternalStore(
    (onChange) => client.flags.onChange(onChange),
    () => client.flags.has(AI_SUMMARY),
  )
  // Story 5.2: my read cursor as the conversation opened, before marking it read moves it; the summary starts there.
  const [readAtOpen, setReadAtOpen] = useState<number | null>(null)
  if (data && readAtOpen === null) setReadAtOpen(data.readState?.myLastReadSeq ?? 0)
  const unreadAtOpen =
    data && readAtOpen !== null ? unreadSince(data.messages, readAtOpen, client.me) : 0
  const uploads = useUploads(client, conversationId)
  const media = useMemo<MediaSource>(
    () => ({
      url: (mediaId, variant) => client.mediaUrls.get(conversationId, mediaId, variant),
      previewOf: (mediaId) => client.uploads.previewOf(mediaId),
    }),
    [client, conversationId],
  )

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
        {data?.conversation?.type === 'GROUP' && (
          <AiSummarySetting client={client} conversation={data.conversation} />
        )}
      </header>
      {readAtOpen !== null && offersCatchUp(data?.conversation, aiFlag, unreadAtOpen) && (
        <CatchUp
          client={client}
          conversationId={conversationId}
          afterSeq={readAtOpen}
          unread={unreadAtOpen}
        />
      )}
      {live.state === 'failed' && (
        <p role="alert" className="m-auto text-muted">
          Messages could not be loaded. Reload the page.
        </p>
      )}
      {data && (
        <MessageList
          data={data}
          me={client.me}
          onRetry={(id) => void client.outbox.retry(id)}
          uploads={uploads}
          media={media}
          onRetryUpload={(id) => client.uploads.retry(id)}
          onDismissUpload={(id) => client.uploads.dismiss(id)}
          onDelete={(seq) => client.deleteMessage(conversationId, seq)}
        />
      )}
      <Composer
        onSend={(body) => client.send(conversationId, body)}
        onSendImage={(file) => client.sendImage(conversationId, file)}
      />
    </section>
  )
}

/** Story 4.1: this conversation's photos still uploading, re-read whenever one moves. */
function useUploads(client: HdraClient, conversationId: string) {
  const version = useSyncExternalStore(
    (onChange) => client.uploads.onChange(onChange),
    () => client.uploads.version,
  )
  // oxlint-disable-next-line react-hooks/exhaustive-deps -- version is the change signal
  return useMemo(() => client.uploads.list(conversationId), [client, conversationId, version])
}
