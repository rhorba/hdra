import { useEffect, useRef, useState, type KeyboardEvent } from 'react'
import { ApiError, type UserSummary } from '../core/api'
import type { HdraClient } from '../core/hdraClient'

/** Story 3.0: the directory answers from two characters. */
export const MIN_QUERY = 2
export const SEARCH_DELAY_MS = 250

export interface NewChatDialogProps {
  client: HdraClient
  onStarted: (conversationId: string) => void
  onClose: () => void
  searchDelayMs?: number
}

/** The answer for one query; while the query typed has no answer yet, the dialog is searching. */
type Answer = { query: string; users: UserSummary[] } | { query: string; failed: true }

/** UX journey 1: search people by name, pick one, and the direct conversation opens. */
export function NewChatDialog({
  client,
  onStarted,
  onClose,
  searchDelayMs = SEARCH_DELAY_MS,
}: NewChatDialogProps) {
  const [q, setQ] = useState('')
  const [answer, setAnswer] = useState<Answer | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [starting, setStarting] = useState(false)
  const input = useRef<HTMLInputElement>(null)
  const dialog = useRef<HTMLDivElement>(null)
  const query = q.trim()
  const tooShort = [...query].length < MIN_QUERY
  const current = answer?.query === query ? answer : null
  const users = current && 'users' in current ? current.users : null

  useEffect(() => {
    const opener = document.activeElement as HTMLElement | null
    input.current?.focus()
    // On close focus goes back to the opener; when a chat starts, the chat's heading takes it right after.
    return () => opener?.focus?.()
  }, [])

  useEffect(() => {
    if (tooShort) return
    const abort = new AbortController()
    const timer = setTimeout(() => {
      client.api
        .searchUsers(query, abort.signal)
        .then((found) => setAnswer({ query, users: found }))
        .catch(() => {
          if (!abort.signal.aborted) setAnswer({ query, failed: true })
        })
    }, searchDelayMs)
    return () => {
      clearTimeout(timer)
      abort.abort()
    }
  }, [client, query, tooShort, searchDelayMs])

  async function start(user: UserSummary) {
    setStarting(true)
    setError(null)
    try {
      onStarted((await client.conversations.startDirect(user.id)).id)
    } catch (e) {
      setError(
        e instanceof ApiError && e.detail ? e.detail : 'Could not start the chat. Try again.',
      )
      setStarting(false)
    }
  }

  /** Escape closes; Tab stays inside the dialog (aria-modal). */
  function onKeyDown(event: KeyboardEvent) {
    if (event.key === 'Escape') {
      onClose()
      return
    }
    if (event.key !== 'Tab' || !dialog.current) return
    const focusable = [
      ...dialog.current.querySelectorAll<HTMLElement>('button:not([disabled]), input'),
    ]
    const first = focusable[0]
    const last = focusable[focusable.length - 1]
    if (event.shiftKey && document.activeElement === first) {
      event.preventDefault()
      last.focus()
    } else if (!event.shiftKey && document.activeElement === last) {
      event.preventDefault()
      first.focus()
    }
  }

  return (
    <div
      className="fixed inset-0 z-10 grid place-items-center bg-black/40 p-4"
      onKeyDown={onKeyDown}
    >
      <div
        ref={dialog}
        role="dialog"
        aria-modal="true"
        aria-labelledby="new-chat-title"
        className="flex max-h-[80svh] w-full max-w-md flex-col gap-3 rounded-xl bg-panel p-4 shadow-xl"
      >
        <div className="flex items-center justify-between">
          <h2 id="new-chat-title" className="text-lg font-semibold">
            Start a chat
          </h2>
          <button type="button" onClick={onClose} className="rounded px-2 py-1" aria-label="Close">
            ✕
          </button>
        </div>
        <label htmlFor="people-search" className="text-sm text-muted">
          Search people by name
        </label>
        <input
          id="people-search"
          ref={input}
          type="search"
          autoComplete="off"
          value={q}
          onChange={(e) => setQ(e.target.value)}
          className="rounded-lg bg-bg px-3 py-2"
        />
        <div aria-live="polite" className="text-sm text-muted">
          {tooShort && `Type at least ${MIN_QUERY} letters.`}
          {!tooShort && !current && 'Searching…'}
          {!tooShort && current && !users && 'Search is unavailable right now.'}
          {!tooShort && users?.length === 0 && 'Nobody found.'}
        </div>
        {!tooShort && users && users.length > 0 && (
          <ul className="overflow-y-auto">
            {users.map((user) => (
              <li key={user.id}>
                <button
                  type="button"
                  disabled={starting}
                  onClick={() => void start(user)}
                  className="w-full rounded px-3 py-2 text-left hover:bg-bg disabled:opacity-50"
                >
                  {user.name}
                </button>
              </li>
            ))}
          </ul>
        )}
        {error && <p role="alert">{error}</p>}
      </div>
    </div>
  )
}
