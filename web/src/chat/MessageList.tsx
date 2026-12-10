import { useEffect, useRef, type UIEvent } from 'react'
import { chatItems, nameOf, tickOf, type ChatItem } from '../core/views'
import type { ChatData } from './queries'
import { Ticks } from './Ticks'

/** Within this distance of the end, the reader counts as at the bottom. */
const NEAR_BOTTOM_PX = 80

const TIME = new Intl.DateTimeFormat(undefined, { hour: '2-digit', minute: '2-digit' })

export interface MessageListProps {
  data: ChatData
  me: string
  onRetry: (clientMsgId: string) => void
}

/** UI doc: `role="log"` with polite announcements; own bubbles saffron on the right, others sand on the left. */
export function MessageList({ data, me, onRetry }: MessageListProps) {
  const items = chatItems(data.messages, data.queued, me)
  const end = useRef<HTMLLIElement>(null)
  /** Whether the reader is at the bottom: new messages scroll into view only then, or when the newest is mine. */
  const atBottom = useRef(true)
  const group = data.conversation?.type === 'GROUP'
  const newest = items.at(-1)
  const newestMine = newest !== undefined && (newest.kind === 'queued' || newest.mine)

  useEffect(() => {
    if (atBottom.current || newestMine) end.current?.scrollIntoView?.({ block: 'end' })
  }, [items.length, newestMine])

  function onScroll(event: UIEvent<HTMLOListElement>) {
    const list = event.currentTarget
    atBottom.current = list.scrollHeight - list.scrollTop - list.clientHeight < NEAR_BOTTOM_PX
  }

  function bubble(item: ChatItem) {
    if (item.kind === 'queued') {
      const { entry } = item
      return (
        <li key={item.key} className="flex justify-end">
          <div className="max-w-[80%] rounded-2xl rounded-br-sm bg-bubble-own px-3 py-2 text-[15px] text-on-own">
            <p className="whitespace-pre-wrap break-words">{entry.body}</p>
            {entry.state === 'failed' ? (
              <button
                type="button"
                onClick={() => onRetry(entry.clientMsgId)}
                className="mt-1 text-[13px] font-medium text-on-own-danger underline"
              >
                Not sent, tap to retry
              </button>
            ) : (
              <p className="mt-0.5 text-right text-[13px] text-on-own-muted">
                <Ticks tick="pending" />
              </p>
            )}
          </div>
        </li>
      )
    }
    const { message, mine } = item
    const text = message.unreadable ? 'This message could not be decrypted.' : (message.body ?? '')
    return (
      <li key={item.key} className={mine ? 'flex justify-end' : 'flex justify-start'}>
        <div
          className={
            mine
              ? 'max-w-[80%] rounded-2xl rounded-br-sm bg-bubble-own px-3 py-2 text-[15px] text-on-own'
              : 'max-w-[80%] rounded-2xl rounded-bl-sm bg-bubble-other px-3 py-2 text-[15px]'
          }
        >
          {group && !mine && (
            <p className="text-[13px] font-semibold text-accent">
              {nameOf(data.conversation, message.senderId)}
            </p>
          )}
          <p
            className={
              message.unreadable
                ? `italic ${mine ? 'text-on-own-muted' : 'text-muted'}`
                : 'whitespace-pre-wrap break-words'
            }
          >
            {text}
          </p>
          <p
            className={`mt-0.5 flex justify-end gap-1 text-[13px] tabular-nums ${mine ? 'text-on-own-muted' : 'text-muted'}`}
          >
            <time dateTime={new Date(message.ts).toISOString()}>{TIME.format(message.ts)}</time>
            {mine && <Ticks tick={tickOf(message.seq, data.conversation, data.readState, me)} />}
          </p>
        </div>
      </li>
    )
  }

  return (
    <ol
      role="log"
      aria-live="polite"
      aria-label="Messages"
      onScroll={onScroll}
      className="flex flex-1 flex-col gap-1 overflow-y-auto p-3"
    >
      {items.length === 0 && <li className="m-auto text-muted">No messages yet. Say salam.</li>}
      {items.map(bubble)}
      <li ref={end} aria-hidden="true" />
    </ol>
  )
}
