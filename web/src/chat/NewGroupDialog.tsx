import { useEffect, useRef, useState, type FormEvent } from 'react'
import { errorText, MAX_GROUP_TITLE, type UserSummary } from '../core/api'
import type { HdraClient } from '../core/hdraClient'
import { Dialog } from './Dialog'
import { PeoplePicker } from './PeoplePicker'

export interface NewGroupDialogProps {
  client: HdraClient
  onCreated: (conversationId: string) => void
  onClose: () => void
}

/** UX journey 4: a name and at least one other person; the group opens once the server has made it. */
export function NewGroupDialog({ client, onCreated, onClose }: NewGroupDialogProps) {
  const [title, setTitle] = useState('')
  const [picked, setPicked] = useState<UserSummary[]>([])
  const [creating, setCreating] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const name = useRef<HTMLInputElement>(null)
  const ready = title.trim() !== '' && picked.length > 0 && !creating

  useEffect(() => name.current?.focus(), [])

  async function create(event: FormEvent) {
    event.preventDefault()
    if (!ready) return
    setCreating(true)
    setError(null)
    try {
      const group = await client.conversations.createGroup(
        title.trim(),
        picked.map((p) => p.id),
      )
      onCreated(group.id)
    } catch (e) {
      setError(errorText(e, 'Could not create the group. Try again.'))
      setCreating(false)
    }
  }

  return (
    <Dialog title="New group" onClose={onClose}>
      <form onSubmit={(e) => void create(e)} className="flex min-h-0 flex-col gap-3">
        <label htmlFor="group-name" className="text-sm text-muted">
          Group name
        </label>
        <input
          id="group-name"
          ref={name}
          autoComplete="off"
          maxLength={MAX_GROUP_TITLE}
          value={title}
          onChange={(e) => setTitle(e.target.value)}
          className="rounded-lg bg-bg px-3 py-2"
        />
        <PeoplePicker client={client} picked={picked} onChange={setPicked} />
        {error && <p role="alert">{error}</p>}
        <button
          type="submit"
          disabled={!ready}
          className="self-end rounded bg-accent px-3 py-1.5 font-medium text-panel disabled:opacity-50"
        >
          Create group
        </button>
      </form>
    </Dialog>
  )
}
