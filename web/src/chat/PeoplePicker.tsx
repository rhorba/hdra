import { useRef, useState } from 'react'
import type { UserSummary } from '../core/api'
import type { HdraClient } from '../core/hdraClient'
import { usePeopleSearch } from './usePeopleSearch'

export interface PeoplePickerProps {
  client: HdraClient
  picked: UserSummary[]
  onChange: (picked: UserSummary[]) => void
  /** Ids already in the group: shown, but not to be picked. */
  members?: ReadonlySet<string>
  autoFocus?: boolean
}

/** Story 7.1: search people by name and pick several; those picked stay listed above the search. */
export function PeoplePicker({
  client,
  picked,
  onChange,
  members,
  autoFocus = false,
}: PeoplePickerProps) {
  const [q, setQ] = useState('')
  const input = useRef<HTMLInputElement>(null)
  const { users, hint } = usePeopleSearch(client, q)
  const isPicked = (user: UserSummary) => picked.some((p) => p.id === user.id)

  function toggle(user: UserSummary) {
    onChange(isPicked(user) ? picked.filter((p) => p.id !== user.id) : [...picked, user])
  }

  return (
    <>
      {picked.length > 0 && (
        <ul aria-label="Picked" className="flex max-h-28 flex-wrap gap-2 overflow-y-auto">
          {picked.map((user) => (
            <li key={user.id} className="max-w-full">
              <button
                type="button"
                aria-label={`Remove ${user.name}`}
                onClick={() => {
                  toggle(user)
                  input.current?.focus() // this button is about to go
                }}
                className="flex max-w-full items-center gap-1 rounded-full bg-accent/15 px-3 py-1 text-sm text-text"
              >
                <span className="truncate">{user.name}</span>
                <span aria-hidden="true">✕</span>
              </button>
            </li>
          ))}
        </ul>
      )}
      <label htmlFor="people-picker" className="text-sm text-muted">
        Search people by name
      </label>
      <input
        id="people-picker"
        ref={input}
        type="search"
        autoComplete="off"
        // oxlint-disable-next-line jsx-a11y/no-autofocus -- the first field of a dialog the user just opened
        autoFocus={autoFocus}
        value={q}
        onChange={(e) => setQ(e.target.value)}
        // Enter searches; it must not submit the form around the picker.
        onKeyDown={(e) => {
          if (e.key === 'Enter') e.preventDefault()
        }}
        className="rounded-lg bg-bg px-3 py-2"
      />
      <div aria-live="polite" className="text-sm text-muted">
        {hint}
      </div>
      {users && (
        <ul aria-label="Results" className="min-h-12 overflow-y-auto">
          {users.map((user) => {
            const member = members?.has(user.id) ?? false
            return (
              <li key={user.id}>
                <button
                  type="button"
                  disabled={member}
                  aria-pressed={member ? undefined : isPicked(user)}
                  onClick={() => toggle(user)}
                  className="flex w-full items-center justify-between gap-2 rounded px-3 py-2 text-left hover:bg-bg disabled:text-muted disabled:hover:bg-transparent"
                >
                  <span className="truncate">{user.name}</span>{' '}
                  {member && <span className="shrink-0 text-xs">Already in the group</span>}
                  {isPicked(user) && <span aria-hidden="true">✓</span>}
                </button>
              </li>
            )
          })}
        </ul>
      )}
    </>
  )
}
