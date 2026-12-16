import { useEffect, useRef, useState, type KeyboardEvent, type UIEvent } from 'react'
import { canDelete, type DeleteOutcome } from '../core/deleteMessage'
import type { Upload } from '../core/mediaUpload'
import { DELETED_TEXT, chatItems, displaySize, nameOf, tickOf, type ChatItem } from '../core/views'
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
  /** Story 4.4: delete one of my messages for everyone; without it no delete action is offered. */
  onDelete?: (seq: number) => Promise<DeleteOutcome>
  /** The device clock, for the one-hour delete window (the server is the judge). */
  now?: () => number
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

const DELETE_ERROR: Record<Exclude<DeleteOutcome, 'deleted'>, string> = {
  'too-late': 'This message can no longer be deleted.',
  failed: 'Could not delete this message.',
  'try-again': 'Could not delete right now. Try again.',
}

/**
 * Story 4.4: "Delete for everyone" on my own bubble, with a confirm step. Not optimistic: it shows "Deleting…" until
 * the server answers; on success the bubble becomes a tombstone and this unmounts, so focus moves to the bubble; on a
 * failure it returns to the action. On hover-capable screens it shows on hover or focus; on touch screens always.
 */
function DeleteAction({ onDelete }: { onDelete: () => Promise<DeleteOutcome> }) {
  const [step, setStep] = useState<'idle' | 'confirm' | 'pending'>('idle')
  const [error, setError] = useState<string | null>(null)
  const opener = useRef<HTMLButtonElement>(null)
  const cancel = useRef<HTMLButtonElement>(null)
  const wrapper = useRef<HTMLDivElement>(null)
  const pending = useRef<HTMLParagraphElement>(null)
  const refocus = useRef(false)

  useEffect(() => {
    if (step === 'confirm') cancel.current?.focus()
    // The confirm button just unmounted: keep focus on the action instead of letting it fall to the page.
    if (step === 'pending') pending.current?.focus()
    if (step === 'idle' && refocus.current) {
      refocus.current = false
      opener.current?.focus()
    }
  }, [step])

  function back() {
    refocus.current = true
    setStep('idle')
  }

  async function confirm() {
    // Taken now: the bubble (its list item) outlives this action, which is gone once the tombstone renders.
    const bubble = wrapper.current?.closest('li')
    setStep('pending')
    setError(null)
    const outcome = await onDelete()
    if (outcome === 'deleted') {
      bubble?.focus()
      return
    }
    setError(DELETE_ERROR[outcome])
    back()
  }

  function onKeyDown(event: KeyboardEvent) {
    if (event.key === 'Escape') back()
  }

  return (
    <div ref={wrapper} className="mt-0.5 text-right text-[13px]">
      {step === 'idle' && (
        <button
          ref={opener}
          type="button"
          onClick={() => setStep('confirm')}
          aria-label="Delete for everyone"
          className="text-on-own-muted underline opacity-0 group-hover:opacity-100 focus:opacity-100 pointer-coarse:opacity-100"
        >
          Delete
        </button>
      )}
      {step === 'confirm' && (
        <div
          role="group"
          aria-label="Delete for everyone?"
          onKeyDown={onKeyDown}
          className="flex items-center justify-end gap-3"
        >
          <span>Delete for everyone?</span>
          <button
            type="button"
            onClick={() => void confirm()}
            className="font-medium text-on-own-danger underline"
          >
            Delete
          </button>
          <button ref={cancel} type="button" onClick={back} className="text-on-own-muted underline">
            Cancel
          </button>
        </div>
      )}
      {step === 'pending' && (
        <p ref={pending} tabIndex={-1} className="text-on-own-muted outline-none">
          Deleting…
        </p>
      )}
      {error && (
        <p role="alert" className="font-medium text-on-own-danger">
          {error}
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
  onDelete,
  now = Date.now,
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
    const muted = message.deleted || message.unreadable
    const text = message.deleted
      ? DELETED_TEXT
      : message.unreadable
        ? 'This message could not be decrypted.'
        : (message.body ?? '')
    const photo = !muted && message.media
    const sender = nameOf(data.conversation, message.senderId)
    const deletable = onDelete !== undefined && canDelete(message, me, now())
    return (
      <li
        key={item.key}
        // Mine can take focus from script only: where focus lands after a delete (4.4).
        tabIndex={mine ? -1 : undefined}
        className={mine ? 'group flex justify-end' : 'flex justify-start'}
      >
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
                muted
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
          {deletable && <DeleteAction onDelete={() => onDelete(message.seq)} />}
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
