import { useEffect, useRef, useState } from 'react'
import { errorText, type ConversationView, type MemberView, type UserSummary } from '../core/api'
import type { HdraClient } from '../core/hdraClient'
import { AiSummarySwitch } from './AiSummarySetting'
import { ConfirmDialog, Dialog } from './Dialog'
import { PeoplePicker } from './PeoplePicker'

export interface GroupPanelProps {
  client: HdraClient
  conversation: ConversationView
  onClose: () => void
  onLeaving: (leaving: boolean) => void
}

/** What waits for a confirmation. */
type Asking = { kind: 'remove' | 'admin'; member: MemberView } | { kind: 'leave' }

/** Me first, then admins, then the others, each by name. */
function ordered(members: MemberView[], me: string): MemberView[] {
  const rank = (m: MemberView) => (m.userId === me ? 0 : m.role === 'ADMIN' ? 1 : 2)
  return [...members].sort((a, b) => rank(a) - rank(b) || a.name.localeCompare(b.name))
}

/**
 * Story 7.1, opened from a group's title: its members, and what I may do. An admin adds and removes people, makes
 * others admins and switches AI summaries; anyone may leave, unless the server's rules forbid it (the last admin, or a
 * group of two), and then the panel says why. Nothing is shown before the server has taken it.
 */
export function GroupPanel({ client, conversation, onClose, onLeaving }: GroupPanelProps) {
  const [asking, setAsking] = useState<Asking | null>(null)
  const [adding, setAdding] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const heading = useRef<HTMLHeadingElement>(null)

  const { members } = conversation
  const title = conversation.title ?? 'Group'
  const mine = members.find((m) => m.userId === client.me)
  const admin = mine?.role === 'ADMIN'
  const pair = members.length <= 2
  const onlyAdmin = admin && members.filter((m) => m.role === 'ADMIN').length === 1

  useEffect(() => heading.current?.focus(), [])

  async function change(action: () => Promise<unknown>, fallback: string) {
    setAsking(null)
    setError(null)
    setBusy(true)
    try {
      await action()
      // The button pressed may be gone with its row.
      heading.current?.focus()
    } catch (e) {
      setError(errorText(e, fallback))
      // A refusal often means the group moved on without this screen: show what the server holds.
      void client.conversations.refresh().catch(() => undefined)
    } finally {
      setBusy(false)
    }
  }

  function confirmed(asked: Asking) {
    const { id } = conversation
    if (asked.kind === 'leave') {
      return change(async () => {
        // Said first: the live frame can take the group away before the answer is here.
        onLeaving(true)
        try {
          await client.conversations.leave(id, client.me)
        } catch (e) {
          onLeaving(false)
          throw e
        }
      }, 'Could not leave the group. Try again.')
    }
    const { userId, name } = asked.member
    return asked.kind === 'remove'
      ? change(
          () => client.conversations.changeMembers(id, { remove: [userId] }),
          `Could not remove ${name}. Try again.`,
        )
      : change(
          () => client.conversations.makeAdmin(id, userId),
          `Could not make ${name} an admin. Try again.`,
        )
  }

  return (
    <aside
      aria-label="Group info"
      onKeyDown={(e) => {
        if (e.key === 'Escape') onClose()
      }}
      className="flex min-h-0 w-full flex-col gap-4 overflow-y-auto bg-panel p-3 lg:w-80 lg:shrink-0 lg:border-l lg:border-black/10"
    >
      <div className="flex items-center justify-between">
        <h2 ref={heading} tabIndex={-1} className="font-semibold outline-none">
          Group info
        </h2>
        <button
          type="button"
          onClick={onClose}
          aria-label="Close group info"
          className="rounded px-2 py-1"
        >
          ✕
        </button>
      </div>
      <div>
        <p className="text-lg font-semibold break-words">{title}</p>
        <p className="text-sm text-muted">
          {members.length} {members.length === 1 ? 'member' : 'members'}
        </p>
      </div>
      {error && (
        <p role="alert" className="text-sm text-danger">
          {error}
        </p>
      )}
      {admin && <AiSummarySwitch client={client} conversation={conversation} />}
      {admin && (
        <button
          type="button"
          disabled={busy}
          onClick={() => setAdding(true)}
          className="self-start rounded bg-accent px-3 py-1.5 text-sm font-medium text-panel disabled:opacity-50"
        >
          Add people
        </button>
      )}
      <ul aria-label="Members" className="flex flex-col">
        {ordered(members, client.me).map((member) => (
          <li
            key={member.userId}
            className="flex flex-wrap items-center gap-x-2 gap-y-1 border-b border-black/5 py-2 dark:border-white/10"
          >
            <span data-name className="min-w-0 flex-1 break-words">
              {member.userId === client.me ? `${member.name} (you)` : member.name}
            </span>
            {member.role === 'ADMIN' && (
              <span className="rounded-full bg-accent/15 px-2 py-0.5 text-xs font-medium text-accent">
                Admin
              </span>
            )}
            {admin && member.userId !== client.me && (
              <span className="flex gap-1 text-sm">
                {member.role !== 'ADMIN' && (
                  <button
                    type="button"
                    disabled={busy}
                    aria-label={`Make ${member.name} an admin`}
                    onClick={() => setAsking({ kind: 'admin', member })}
                    className="rounded px-2 py-1 text-accent hover:bg-bg disabled:opacity-50"
                  >
                    Make admin
                  </button>
                )}
                {!pair && (
                  <button
                    type="button"
                    disabled={busy}
                    aria-label={`Remove ${member.name}`}
                    onClick={() => setAsking({ kind: 'remove', member })}
                    className="rounded px-2 py-1 text-danger hover:bg-bg disabled:opacity-50"
                  >
                    Remove
                  </button>
                )}
              </span>
            )}
          </li>
        ))}
      </ul>
      {pair ? (
        <p className="text-sm text-muted">
          A group needs at least two members, so nobody can leave or be removed now.
        </p>
      ) : onlyAdmin ? (
        <p className="text-sm text-muted">
          You are the only admin. Make someone else an admin before you leave.
        </p>
      ) : (
        <button
          type="button"
          disabled={busy}
          onClick={() => setAsking({ kind: 'leave' })}
          className="self-start rounded px-2 py-1 font-medium text-danger hover:bg-bg disabled:opacity-50"
        >
          Leave group
        </button>
      )}
      {asking && (
        <ConfirmDialog
          {...question(asking, title)}
          onConfirm={() => void confirmed(asking)}
          onCancel={() => setAsking(null)}
        />
      )}
      {adding && (
        <AddPeopleDialog
          client={client}
          conversation={conversation}
          onClose={() => setAdding(false)}
        />
      )}
    </aside>
  )
}

function question(asking: Asking, title: string) {
  switch (asking.kind) {
    case 'leave':
      return {
        title: `Leave ${title}?`,
        copy: 'You will not get new messages from this group.',
        action: 'Leave',
        danger: true,
      }
    case 'remove':
      return {
        title: `Remove ${asking.member.name}?`,
        copy: 'They will not get new messages from this group.',
        action: 'Remove',
        danger: true,
      }
    case 'admin':
      return {
        title: `Make ${asking.member.name} an admin?`,
        copy: 'Admins can add and remove anyone, you included. The only way to undo this is to remove them from the group.',
        action: 'Make admin',
      }
  }
}

function AddPeopleDialog({ client, conversation, onClose }: Omit<GroupPanelProps, 'onLeaving'>) {
  const [picked, setPicked] = useState<UserSummary[]>([])
  const [saving, setSaving] = useState(false)
  const [error, setError] = useState<string | null>(null)

  async function add() {
    setSaving(true)
    setError(null)
    try {
      await client.conversations.changeMembers(conversation.id, { add: picked.map((p) => p.id) })
      onClose()
    } catch (e) {
      setError(errorText(e, 'Could not add them. Try again.'))
      setSaving(false)
      void client.conversations.refresh().catch(() => undefined)
    }
  }

  return (
    <Dialog title="Add people" onClose={onClose}>
      <p className="text-sm text-muted">They will see messages sent after they join.</p>
      <PeoplePicker
        client={client}
        picked={picked}
        onChange={setPicked}
        members={new Set(conversation.members.map((m) => m.userId))}
        autoFocus
      />
      {error && <p role="alert">{error}</p>}
      <button
        type="button"
        disabled={picked.length === 0 || saving}
        onClick={() => void add()}
        className="self-end rounded bg-accent px-3 py-1.5 font-medium text-panel disabled:opacity-50"
      >
        Add
      </button>
    </Dialog>
  )
}
