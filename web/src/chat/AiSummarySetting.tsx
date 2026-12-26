import { useRef, useState } from 'react'
import type { ConversationView } from '../core/api'
import type { HdraClient } from '../core/hdraClient'
import { ConfirmDialog } from './Dialog'

/** Security doc §4: enabling says where the text goes. */
export const ENABLE_COPY =
  'Message text from this group will be sent to the AI provider to make summaries. Turn on?'
export const SWITCH_FAILED = 'Could not change AI summaries. Try again.'

/** Story 5.2, in a group's header: every member sees that the group is opted in. */
export function AiSummaryBadge() {
  return (
    <span className="ml-auto shrink-0 rounded-full bg-accent/15 px-2 py-0.5 text-xs font-medium text-accent">
      AI summaries on
    </span>
  )
}

export interface AiSummarySwitchProps {
  client: HdraClient
  conversation: ConversationView
}

/**
 * Story 5.2, in the group panel (7.1) and for admins only, whatever their own flag says (the opt-in belongs to the
 * group). Turning it on asks first; the change shows at once and is rolled back, with a message, if the server refuses.
 */
export function AiSummarySwitch({ client, conversation }: AiSummarySwitchProps) {
  const [optimistic, setOptimistic] = useState<boolean | null>(null)
  const [pending, setPending] = useState(false)
  const [confirming, setConfirming] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const toggle = useRef<HTMLButtonElement>(null)
  const stored = conversation.summaryEnabled === true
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
    <div className="flex flex-col items-start gap-1">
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
        className="-ml-2 flex items-center gap-2 rounded px-2 py-1 text-sm aria-disabled:opacity-60"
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
      {error && (
        <p role="alert" className="text-xs text-muted">
          {error}
        </p>
      )}
      {confirming && (
        <ConfirmDialog
          title="Turn on AI summaries"
          copy={ENABLE_COPY}
          action="Turn on"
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
