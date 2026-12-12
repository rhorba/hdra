import { useEffect, useRef, type UIEvent } from 'react'
import type { Upload } from '../core/mediaUpload'
import { chatItems, displaySize, nameOf, tickOf, type ChatItem } from '../core/views'
import { Photo, type MediaSource } from './ImageBubble'
import type { ChatData } from './queries'
import { Ticks } from './Ticks'

/** Within this distance of the end, the reader counts as at the bottom. */
const NEAR_BOTTOM_PX = 80

const TIME = new Intl.DateTimeFormat(undefined, { hour: '2-digit', minute: '2-digit' })

export interface MessageListProps {
  data: ChatData
  me: string
  onRetry: (clientMsgId: string) => void
  /** Story 4.1: photos of this conversation still uploading. */
  uploads?: Upload[]
  media?: MediaSource
  onRetryUpload?: (id: string) => void
  onDismissUpload?: (id: string) => void
}

const NO_MEDIA: MediaSource = {
  url: () => Promise.reject(new Error('No media source')),
  previewOf: () => undefined,
}

/** A photo on its way: the local preview, dimmed, with progress; a failed one offers retry and remove. */
function UploadBubble({
  upload,
  onRetry,
  onDismiss,
}: {
  upload: Upload
  onRetry: (id: string) => void
  onDismiss: (id: string) => void
}) {
  const percent = Math.round(upload.progress * 100)
  return (
    <div className="max-w-[80%] rounded-2xl rounded-br-sm bg-bubble-own p-1 text-[15px] text-on-own">
      <div style={displaySize(upload.w, upload.h)} className="relative overflow-hidden rounded-xl">
        <img
          src={upload.preview}
          alt="Photo being sent"
          className="h-full w-full object-cover opacity-60"
        />
        {upload.state === 'uploading' && (
          <div
            role="progressbar"
            aria-label="Uploading photo"
            aria-valuemin={0}
            aria-valuemax={100}
            aria-valuenow={percent}
            className="absolute inset-x-2 bottom-2 h-1.5 overflow-hidden rounded-full bg-white/50"
          >
            <div className="h-full bg-accent" style={{ width: `${percent}%` }} />
          </div>
        )}
      </div>
      {upload.state === 'failed' ? (
        <p className="mt-1 flex gap-3 px-2 text-[13px] font-medium">
          <button
            type="button"
            onClick={() => onRetry(upload.id)}
            className="text-on-own-danger underline"
          >
            Not sent, tap to retry
          </button>
          <button
            type="button"
            onClick={() => onDismiss(upload.id)}
            className="text-on-own-muted underline"
          >
            Remove
          </button>
        </p>
      ) : (
        <p className="mt-0.5 px-2 text-right text-[13px] text-on-own-muted">
          <Ticks tick="pending" />
        </p>
      )}
    </div>
  )
}

/** UI doc: `role="log"` with polite announcements; own bubbles saffron on the right, others sand on the left. */
export function MessageList({
  data,
  me,
  onRetry,
  uploads = [],
  media = NO_MEDIA,
  onRetryUpload = () => undefined,
  onDismissUpload = () => undefined,
}: MessageListProps) {
  const items = chatItems(data.messages, data.queued, me, uploads)
  const end = useRef<HTMLLIElement>(null)
  /** Whether the reader is at the bottom: new messages scroll into view only then, or when the newest is mine. */
  const atBottom = useRef(true)
  const group = data.conversation?.type === 'GROUP'
  const newest = items.at(-1)
  const newestMine = newest !== undefined && (newest.kind !== 'stored' || newest.mine)

  useEffect(() => {
    if (atBottom.current || newestMine) end.current?.scrollIntoView?.({ block: 'end' })
  }, [items.length, newestMine])

  function onScroll(event: UIEvent<HTMLOListElement>) {
    const list = event.currentTarget
    atBottom.current = list.scrollHeight - list.scrollTop - list.clientHeight < NEAR_BOTTOM_PX
  }

  function bubble(item: ChatItem) {
    if (item.kind === 'upload') {
      return (
        <li key={item.key} className="flex justify-end">
          <UploadBubble upload={item.upload} onRetry={onRetryUpload} onDismiss={onDismissUpload} />
        </li>
      )
    }
    if (item.kind === 'queued') {
      const { entry } = item
      return (
        <li key={item.key} className="flex justify-end">
          <div
            className={`max-w-[80%] rounded-2xl rounded-br-sm bg-bubble-own text-[15px] text-on-own ${entry.media ? 'p-1' : 'px-3 py-2'}`}
          >
            {entry.media ? (
              <Photo media={entry.media} source={media} alt="Your photo" />
            ) : (
              <p className="whitespace-pre-wrap break-words">{entry.body}</p>
            )}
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
    const photo = !message.unreadable && message.media
    const sender = nameOf(data.conversation, message.senderId)
    return (
      <li key={item.key} className={mine ? 'flex justify-end' : 'flex justify-start'}>
        <div
          className={
            mine
              ? `max-w-[80%] rounded-2xl rounded-br-sm bg-bubble-own text-[15px] text-on-own ${photo ? 'p-1' : 'px-3 py-2'}`
              : `max-w-[80%] rounded-2xl rounded-bl-sm bg-bubble-other text-[15px] ${photo ? 'p-1' : 'px-3 py-2'}`
          }
        >
          {group && !mine && (
            <p className={`text-[13px] font-semibold text-accent ${photo ? 'px-2' : ''}`}>
              {sender}
            </p>
          )}
          {photo ? (
            <Photo
              media={photo}
              source={media}
              alt={mine ? 'Your photo' : `Photo from ${sender}`}
            />
          ) : (
            <p
              className={
                message.unreadable
                  ? `italic ${mine ? 'text-on-own-muted' : 'text-muted'}`
                  : 'whitespace-pre-wrap break-words'
              }
            >
              {text}
            </p>
          )}
          <p
            className={`mt-0.5 flex justify-end gap-1 text-[13px] tabular-nums ${photo ? 'px-2' : ''} ${mine ? 'text-on-own-muted' : 'text-muted'}`}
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
