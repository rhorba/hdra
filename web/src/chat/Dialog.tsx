import { useEffect, useRef, useState, type KeyboardEvent, type ReactNode } from 'react'

export interface DialogProps {
  title: string
  onClose: () => void
  children: ReactNode
  /** Id of the text that explains the dialog, if one does. */
  describedBy?: string
  /** A confirmation has its own Cancel and is narrower. */
  compact?: boolean
}

/**
 * The frame of every modal: Escape closes, Tab stays inside, and focus goes back to the opener on close, unless it was moved elsewhere. What is inside
 * takes the first focus. Keys handled here go no further, so Escape closes only the topmost layer.
 */
export function Dialog({ title, onClose, children, describedBy, compact = false }: DialogProps) {
  const dialog = useRef<HTMLDivElement>(null)
  // Read while rendering: by the time effects run, the content has already taken the focus.
  const [opener] = useState(() => document.activeElement as HTMLElement | null)
  const titleId = `dialog-${title.toLowerCase().replace(/[^a-z0-9]+/g, '-')}`

  useEffect(
    () => () => {
      // Only a focus that went away with the dialog: whoever closed it may have moved it on purpose.
      if (document.activeElement === document.body) opener?.focus?.()
    },
    [opener],
  )

  function onKeyDown(event: KeyboardEvent) {
    if (event.key === 'Escape') {
      event.stopPropagation()
      onClose()
      return
    }
    if (event.key !== 'Tab' || !dialog.current) return
    event.stopPropagation()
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
        aria-labelledby={titleId}
        aria-describedby={describedBy}
        className={`flex max-h-[80svh] w-full flex-col gap-3 rounded-xl bg-panel p-4 shadow-xl ${compact ? 'max-w-sm' : 'max-w-md'}`}
      >
        <div className="flex items-center justify-between gap-2">
          <h2 id={titleId} className="min-w-0 text-lg font-semibold break-words">
            {title}
          </h2>
          {!compact && (
            <button
              type="button"
              onClick={onClose}
              className="rounded px-2 py-1"
              aria-label="Close"
            >
              ✕
            </button>
          )}
        </div>
        {children}
      </div>
    </div>
  )
}

export interface ConfirmDialogProps {
  title: string
  copy: string
  action: string
  danger?: boolean
  onConfirm: () => void
  onCancel: () => void
}

/** An in-app confirmation (never window.confirm); Cancel has the focus first. */
export function ConfirmDialog({
  title,
  copy,
  action,
  danger = false,
  onConfirm,
  onCancel,
}: ConfirmDialogProps) {
  const cancel = useRef<HTMLButtonElement>(null)

  useEffect(() => cancel.current?.focus(), [])

  return (
    <Dialog title={title} onClose={onCancel} describedBy="confirm-copy" compact>
      <p id="confirm-copy">{copy}</p>
      <div className="flex justify-end gap-2">
        <button ref={cancel} type="button" onClick={onCancel} className="rounded px-3 py-1.5">
          Cancel
        </button>
        <button
          type="button"
          onClick={onConfirm}
          className={`rounded px-3 py-1.5 font-medium text-panel ${danger ? 'bg-danger' : 'bg-accent'}`}
        >
          {action}
        </button>
      </div>
    </Dialog>
  )
}
