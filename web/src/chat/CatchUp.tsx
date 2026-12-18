import { useState } from 'react'
import { ApiError, type SummaryResult } from '../core/api'
import type { HdraClient } from '../core/hdraClient'

export const SUMMARY_QUOTA = "You've used today's summaries. Try again tomorrow."
export const SUMMARY_UNAVAILABLE = 'Summary unavailable right now. Try again in a moment.'
export const SUMMARY_FAILED = 'Could not summarise. Try again.'
export const SUMMARY_NOTHING = 'Nothing new to summarise.'

export interface CatchUpProps {
  client: HdraClient
  conversationId: string
  /** My read cursor when the conversation opened: the summary covers what came after it. */
  afterSeq: number
  /** Others' messages after `afterSeq`, counted live. */
  unread: number
}

type State =
  | { kind: 'idle' }
  | { kind: 'loading' }
  | { kind: 'done'; result: SummaryResult }
  | { kind: 'failed'; message: string }

function messageOf(error: unknown): string {
  if (error instanceof ApiError && error.status === 429) return SUMMARY_QUOTA
  if (error instanceof ApiError && error.status === 503) return SUMMARY_UNAVAILABLE
  return SUMMARY_FAILED
}

/**
 * UX journey 5: the "Summarise N unread" pill and the SummaryCard. The summary is plain text for me only (security doc
 * §2): rendered as a text node, never as HTML, markdown or links, and kept nowhere but this open of the conversation.
 */
export function CatchUp({ client, conversationId, afterSeq, unread }: CatchUpProps) {
  const [state, setState] = useState<State>({ kind: 'idle' })
  const [dismissed, setDismissed] = useState(false)
  if (dismissed) return null

  async function summarise() {
    setState({ kind: 'loading' })
    try {
      setState({ kind: 'done', result: await client.summarise(conversationId, afterSeq) })
    } catch (error) {
      setState({ kind: 'failed', message: messageOf(error) })
    }
  }

  return (
    <div className="flex flex-col items-center gap-2 border-b border-black/10 px-3 py-2">
      {state.kind !== 'done' && (
        <button
          type="button"
          disabled={state.kind === 'loading'}
          onClick={() => void summarise()}
          className="rounded-full bg-accent px-3 py-1 text-sm font-medium text-panel disabled:opacity-60"
        >
          ✨ Summarise {unread} unread
        </button>
      )}
      {state.kind !== 'idle' && <SummaryCard state={state} onDismiss={() => setDismissed(true)} />}
    </div>
  )
}

function SummaryCard({
  state,
  onDismiss,
}: {
  state: Exclude<State, { kind: 'idle' }>
  onDismiss: () => void
}) {
  const result = state.kind === 'done' ? state.result : null
  return (
    <section
      aria-label="AI summary"
      className="w-full max-w-xl rounded-xl bg-panel p-3 text-[15px] shadow ring-1 ring-black/10"
    >
      <div className="mb-1 flex items-center justify-between gap-2">
        <span className="rounded bg-accent px-1.5 py-0.5 text-xs font-semibold text-panel">AI</span>
        <button
          type="button"
          onClick={onDismiss}
          aria-label="Dismiss summary"
          className="rounded px-2 py-0.5 text-muted"
        >
          ✕
        </button>
      </div>
      <div aria-live="polite">
        {state.kind === 'loading' && <p className="text-muted">Summarising…</p>}
        {state.kind === 'failed' && <p role="alert">{state.message}</p>}
        {result && result.summary === null && <p className="text-muted">{SUMMARY_NOTHING}</p>}
        {result && result.summary !== null && (
          <>
            {/* A text node only: whatever the model wrote is shown, never interpreted. */}
            <p className="whitespace-pre-line">{result.summary}</p>
            <p className="mt-2 text-[13px] text-muted">
              Based on {result.messageCount} {result.messageCount === 1 ? 'message' : 'messages'}
            </p>
          </>
        )}
      </div>
    </section>
  )
}
