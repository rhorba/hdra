import { useEffect, useMemo, useRef, useState, useSyncExternalStore } from 'react'
import { AI_SUMMARY } from '../core/flags'
import type { HdraClient } from '../core/hdraClient'
import { conversationTitle, offersCatchUp, unreadSince } from '../core/views'
import { AiSummaryBadge } from './AiSummarySetting'
import { CatchUp } from './CatchUp'
import { Composer } from './Composer'
import { GroupPanel } from './GroupPanel'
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
  /** Story 7.1: I asked to leave this group (true), or the server refused (false). */
  onLeaving: (leaving: boolean) => void
}

/**
 * One open conversation. While it is open and the tab is visible, what is held counts as read: READ is marked
 * whenever the gap-free cursor moves, including when a gap below the newest message fills (3.3 review).
 */
export function ChatView({
  client,
  conversationId,
  onBack,
  focusOnOpen = false,
  onLeaving,
}: ChatViewProps) {
  const live = useLiveQuery(
    () => chatData(client.db, conversationId),
    `${client.db.name}:${conversationId}`,
  )
  const data = live.state === 'ready' ? live.value : undefined
  const cursor = data?.cursor ?? 0
  const heading = useRef<HTMLHeadingElement>(null)
  /** Story 7.1: the group panel, beside the chat on wide screens and in its place below that. */
  const [panel, setPanel] = useState(false)
  const panelToggle = useRef<HTMLButtonElement>(null)
  const panelWasOpen = useRef(false)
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

  // Closing the panel gives the focus back to the title, once the chat is visible again.
  useEffect(() => {
    if (panelWasOpen.current && !panel) panelToggle.current?.focus()
    panelWasOpen.current = panel
  }, [panel])

  useEffect(() => {
    const mark = () => {
      if (document.visibilityState === 'visible') void client.markRead(conversationId)
    }
    mark()
    document.addEventListener('visibilitychange', mark)
    return () => document.removeEventListener('visibilitychange', mark)
  }, [client, conversationId, cursor])

  const title = data?.conversation ? conversationTitle(data.conversation, client.me) : ''
  const group = data?.conversation?.type === 'GROUP' ? data.conversation : null

  return (
    <div className="flex min-h-0 flex-1">
      <section
        aria-label={title || 'Conversation'}
        className={`${panel ? 'hidden lg:flex' : 'flex'} min-h-0 min-w-0 flex-1 flex-col`}
      >
        <header className="flex items-center gap-2 border-b border-black/10 bg-panel px-3 py-2">
          <button
            type="button"
            onClick={onBack}
            className="rounded px-2 py-1 md:hidden"
            aria-label="Back to conversations"
          >
            ←
          </button>
          <h2
            ref={heading}
            tabIndex={-1} // A clipping heading would cut the title button's focus ring.
            className={`min-w-0 font-semibold outline-none ${group ? '' : 'truncate'}`}
          >
            {group ? (
              <button
                ref={panelToggle}
                type="button"
                title="Group info"
                aria-expanded={panel}
                onClick={() => setPanel((open) => !open)}
                className="flex max-w-full items-center gap-1 rounded px-1 hover:bg-bg"
              >
                <span className="truncate">{title}</span>
                <span aria-hidden="true" className="text-muted">
                  ›
                </span>
              </button>
            ) : (
              title
            )}
          </h2>
          {group?.summaryEnabled && <AiSummaryBadge />}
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
      {panel && group && (
        <GroupPanel
          onLeaving={onLeaving}
          client={client}
          conversation={group}
          onClose={() => setPanel(false)}
        />
      )}
    </div>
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
