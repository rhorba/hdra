import { useState, type FormEvent, type KeyboardEvent } from 'react'
import { MAX_BODY_CHARS } from '../core/outbox'

export interface ComposerProps {
  onSend: (body: string) => Promise<unknown>
}

/** UI doc: Enter sends, Shift+Enter adds a newline. The text clears at once: the message shows as pending. */
export function Composer({ onSend }: ComposerProps) {
  const [text, setText] = useState('')
  const [error, setError] = useState<string | null>(null)
  const blank = text.trim() === ''

  function submit() {
    if (blank) return
    const body = text
    setText('')
    setError(null)
    onSend(body).catch(() => {
      setText(body)
      setError('Could not queue the message. Try again.')
    })
  }

  function onKeyDown(event: KeyboardEvent<HTMLTextAreaElement>) {
    if (event.key === 'Enter' && !event.shiftKey && !event.nativeEvent.isComposing) {
      event.preventDefault()
      submit()
    }
  }

  function onSubmit(event: FormEvent) {
    event.preventDefault()
    submit()
  }

  return (
    <form
      onSubmit={onSubmit}
      className="flex items-end gap-2 border-t border-black/10 bg-panel p-2"
    >
      <label htmlFor="composer" className="sr-only">
        Message
      </label>
      <textarea
        id="composer"
        rows={1}
        value={text}
        maxLength={MAX_BODY_CHARS}
        onChange={(e) => setText(e.target.value)}
        onKeyDown={onKeyDown}
        placeholder="Message"
        className="max-h-40 min-h-10 flex-1 resize-none rounded-lg bg-bg px-3 py-2 text-[15px]"
      />
      <button
        type="submit"
        disabled={blank}
        className="rounded-lg bg-accent px-4 py-2 font-medium text-white disabled:opacity-40"
      >
        Send
      </button>
      {error && (
        <p role="alert" className="sr-only">
          {error}
        </p>
      )}
    </form>
  )
}
