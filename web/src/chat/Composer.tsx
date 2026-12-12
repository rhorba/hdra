import {
  useRef,
  useState,
  type ChangeEvent,
  type ClipboardEvent,
  type FormEvent,
  type KeyboardEvent,
} from 'react'
import { ImageError } from '../core/imageEncode'
import { MAX_BODY_CHARS } from '../core/outbox'

export interface ComposerProps {
  onSend: (body: string) => Promise<unknown>
  /** Story 4.1: attach or paste a photo; rejects with an ImageError the composer shows as is. */
  onSendImage?: (file: File) => Promise<unknown>
}

/** UI doc: Enter sends, Shift+Enter adds a newline. The text clears at once: the message shows as pending. */
export function Composer({ onSend, onSendImage }: ComposerProps) {
  const [text, setText] = useState('')
  const [error, setError] = useState<string | null>(null)
  /** A photo that could not be sent: shown, not only announced, since nothing else on screen says so. */
  const [photoError, setPhotoError] = useState<string | null>(null)
  const picker = useRef<HTMLInputElement>(null)
  const blank = text.trim() === ''

  function sendPhotos(files: File[]) {
    if (!onSendImage) return
    setPhotoError(null)
    // One at a time: each decode holds a full-size bitmap, and photos go out in the order picked.
    void (async () => {
      for (const file of files) {
        try {
          await onSendImage(file)
        } catch (e) {
          setPhotoError(
            e instanceof ImageError ? e.message : 'Could not send the photo. Try again.',
          )
        }
      }
    })()
  }

  function onPick(event: ChangeEvent<HTMLInputElement>) {
    sendPhotos([...(event.target.files ?? [])])
    // The same file picked twice in a row must fire change again.
    event.target.value = ''
  }

  /** A pasted image is sent as a photo; pasted text stays text. */
  function onPaste(event: ClipboardEvent<HTMLTextAreaElement>) {
    if (!onSendImage) return
    const images = [...event.clipboardData.files].filter((f) => f.type.startsWith('image/'))
    if (images.length === 0) return
    event.preventDefault()
    sendPhotos(images)
  }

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
      className="flex flex-wrap items-end gap-2 border-t border-black/10 bg-panel p-2"
    >
      {photoError && (
        <p role="alert" className="w-full px-1 text-[13px]">
          {photoError}
        </p>
      )}
      {onSendImage && (
        <>
          <input
            ref={picker}
            type="file"
            accept="image/*"
            multiple
            hidden
            onChange={onPick}
            data-testid="photo-input"
          />
          <button
            type="button"
            onClick={() => picker.current?.click()}
            aria-label="Attach photo"
            className="rounded-lg p-2 text-muted hover:bg-bg"
          >
            <svg
              aria-hidden="true"
              viewBox="0 0 24 24"
              className="h-6 w-6"
              fill="none"
              stroke="currentColor"
              strokeWidth="2"
              strokeLinecap="round"
              strokeLinejoin="round"
            >
              <path d="m21.44 11.05-9.19 9.19a6 6 0 0 1-8.49-8.49l8.57-8.57A4 4 0 1 1 18 8.84l-8.59 8.57a2 2 0 0 1-2.83-2.83l8.49-8.48" />
            </svg>
          </button>
        </>
      )}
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
        onPaste={onPaste}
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
