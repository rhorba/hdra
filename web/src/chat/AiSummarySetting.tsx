import { useEffect, useRef, useState, type KeyboardEvent } from 'react'
import type { ConversationView } from '../core/api'
import type { HdraClient } from '../core/hdraClient'

/** Security doc §4: enabling says where the text goes. */
export const ENABLE_COPY =
  'Message text from this group will be sent to the AI provider to make summaries. Turn on?'
export const SWITCH_FAILED = 'Could not change AI summaries. Try again.'

export interface AiSummarySettingProps {
  client: HdraClient
  conversation: ConversationView
}

/**
 * Story 5.2, in a group's header: every member sees "AI summaries on" while the group is opted in; an admin also gets
 * the switch, whatever their own flag says (the opt-in belongs to the group). Turning it on asks first; the change
 * shows at once and is rolled back, with a message, if the server refuses it.
 */
export function AiSummarySetting({ client, conversation }: AiSummarySettingProps) {
  const [optimistic, setOptimistic] = useState<boolean | null>(null)
  const [pending, setPending] = useState(false)
  const [confirming, setConfirming] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const toggle = useRef<HTMLButtonElement>(null)
  const stored = conversation.summaryEnabled === true
  const admin = conversation.members.some((m) => m.userId === client.me && m.role === 'ADMIN')
  // Once the stored row shows what was asked for, it speaks for itself (no flicker before the live query catches up).
  if (optimistic !== null && !pending && optimistic === stored) setOptimistic(null)
  const on = optimistic ?? stored

  async function apply(enabled: boolean) {
    setError(null)
    setPending(true)
    setOptimistic(enabled)
    try {
      await client.setSummaryEnabled(conversation.id, enabled)
    } catch {
      setOptimistic(null) // rolled back: the stored row still holds the old value
      setError(SWITCH_FAILED)
    } finally {
      setPending(false)
    }
  }

  function closeDialog() {
    setConfirming(false)
    toggle.current?.focus()
  }

  return (
    <div className="ml-auto flex shrink-0 items-center gap-2">
      {on && (
        <span className="rounded-full bg-accent/15 px-2 py-0.5 text-xs font-medium text-accent">
          AI summaries on
        </span>
      )}
      {admin && (
        <button
          ref={toggle}
          type="button"
          role="switch"
          aria-checked={on}
          // aria-disabled, not disabled: a disabled button would drop the keyboard focus while the change is saved.
          aria-disabled={pending}
          onClick={() => {
            if (pending) return
            if (on) void apply(false)
            else setConfirming(true)
          }}
          className="flex items-center gap-2 rounded px-2 py-1 text-sm aria-disabled:opacity-60"
        >
          <span>AI summaries</span>
          <span
            aria-hidden="true"
            className={`relative h-5 w-9 rounded-full transition-colors ${on ? 'bg-accent' : 'bg-muted/40'}`}
          >
            <span
              className={`absolute top-0.5 h-4 w-4 rounded-full bg-panel shadow transition-all ${on ? 'left-4' : 'left-0.5'}`}
            />
          </span>
        </button>
      )}
      {error && (
        <p role="alert" className="text-xs text-muted">
          {error}
        </p>
      )}
      {confirming && (
        <ConfirmDialog
          onConfirm={() => {
            closeDialog()
            void apply(true)
          }}
          onCancel={closeDialog}
        />
      )}
    </div>
  )
}

/** An in-app confirmation (never window.confirm): Escape cancels, Tab stays inside, Cancel has focus first. */
function ConfirmDialog({ onConfirm, onCancel }: { onConfirm: () => void; onCancel: () => void }) {
  const dialog = useRef<HTMLDivElement>(null)
  const cancel = useRef<HTMLButtonElement>(null)

  useEffect(() => cancel.current?.focus(), [])

  function onKeyDown(event: KeyboardEvent) {
    if (event.key === 'Escape') {
      onCancel()
      return
    }
    if (event.key !== 'Tab' || !dialog.current) return
    const buttons = [...dialog.current.querySelectorAll<HTMLElement>('button')]
    const first = buttons[0]
    const last = buttons[buttons.length - 1]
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
        aria-labelledby="ai-summary-title"
        aria-describedby="ai-summary-copy"
        className="flex w-full max-w-sm flex-col gap-3 rounded-xl bg-panel p-4 shadow-xl"
      >
        <h2 id="ai-summary-title" className="text-lg font-semibold">
          Turn on AI summaries
        </h2>
        <p id="ai-summary-copy">{ENABLE_COPY}</p>
        <div className="flex justify-end gap-2">
          <button ref={cancel} type="button" onClick={onCancel} className="rounded px-3 py-1.5">
            Cancel
          </button>
          <button
            type="button"
            onClick={onConfirm}
            className="rounded bg-accent px-3 py-1.5 font-medium text-panel"
          >
            Turn on
          </button>
        </div>
      </div>
    </div>
  )
}
