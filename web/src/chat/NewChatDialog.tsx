import { useEffect, useRef, useState } from 'react'
import { errorText, type UserSummary } from '../core/api'
import type { HdraClient } from '../core/hdraClient'
import { Dialog } from './Dialog'
import { usePeopleSearch } from './usePeopleSearch'

export interface NewChatDialogProps {
  client: HdraClient
  onStarted: (conversationId: string) => void
  onNewGroup: () => void
  onClose: () => void
  searchDelayMs?: number
}

/** UX journey 1: search people by name, pick one, and the direct conversation opens; or go on to a new group (7.1). */
export function NewChatDialog({
  client,
  onStarted,
  onNewGroup,
  onClose,
  searchDelayMs,
}: NewChatDialogProps) {
  const [q, setQ] = useState('')
  const [error, setError] = useState<string | null>(null)
  const [starting, setStarting] = useState(false)
  const input = useRef<HTMLInputElement>(null)
  const { users, hint } = usePeopleSearch(client, q, searchDelayMs)

  useEffect(() => input.current?.focus(), [])

  async function start(user: UserSummary) {
    setStarting(true)
    setError(null)
    try {
      onStarted((await client.conversations.startDirect(user.id)).id)
    } catch (e) {
      setError(errorText(e, 'Could not start the chat. Try again.'))
      setStarting(false)
    }
  }

  return (
    <Dialog title="Start a chat" onClose={onClose}>
      <button
        type="button"
        onClick={onNewGroup}
        className="rounded-lg border border-black/10 px-3 py-2 text-left font-medium text-accent hover:bg-bg dark:border-white/15"
      >
        New group
      </button>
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
        {hint}
      </div>
      {users && (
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
    </Dialog>
  )
}
