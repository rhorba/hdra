import { useCallback, useEffect, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import type { MediaVariant } from '../core/api'
import type { MediaRef } from '../core/protocol'
import { displaySize } from '../core/views'

/** Where a photo's pixels come from: this tab's own upload, else a short-lived URL from the server. */
export interface MediaSource {
  url(mediaId: string, variant: MediaVariant): Promise<string>
  previewOf(mediaId: string): string | undefined
}

/** Resolves the URL for one variant; on a load error the thumbnail falls back to the full image once. */
function usePhoto(media: MediaRef, source: MediaSource, variant: MediaVariant) {
  const local = source.previewOf(media.id)
  const [current, setCurrent] = useState<MediaVariant>(variant)
  const [src, setSrc] = useState<string | undefined>(local)
  const [failed, setFailed] = useState(false)

  useEffect(() => {
    if (local) return
    let live = true
    source.url(media.id, current).then(
      (url) => live && setSrc(url),
      () => {
        if (!live) return
        // The thumbnail's URL could not be had: the full image may still be.
        if (current === 'thumb') setCurrent('full')
        else setFailed(true)
      },
    )
    return () => {
      live = false
    }
  }, [local, source, media.id, current])

  function onError() {
    if (!local && current === 'thumb') setCurrent('full')
    else setFailed(true)
  }

  return { src: local ?? src, failed, onError }
}

export interface PhotoProps {
  media: MediaRef
  source: MediaSource
  /** Read by screen readers, e.g. "Photo from Amina". */
  alt: string
}

/** A photo in a bubble: thumbnail sized from the stored w/h; a tap opens the full image. */
export function Photo({ media, source, alt }: PhotoProps) {
  const { src, failed, onError } = usePhoto(media, source, 'thumb')
  const [open, setOpen] = useState(false)
  const opener = useRef<HTMLButtonElement>(null)
  const size = displaySize(media.w, media.h)

  // Focus goes back to the bubble explicitly: a click does not focus a button in every browser (Safari).
  const close = useCallback(() => {
    setOpen(false)
    opener.current?.focus()
  }, [])

  return (
    <>
      <button
        ref={opener}
        type="button"
        onClick={() => setOpen(true)}
        disabled={failed}
        aria-label={`${alt}, open full size`}
        style={size}
        className="block overflow-hidden rounded-xl bg-black/10"
      >
        {failed ? (
          <span className="flex h-full items-center justify-center p-2 text-[13px] text-muted">
            Photo unavailable
          </span>
        ) : (
          src && (
            <img src={src} alt={alt} onError={onError} className="h-full w-full object-cover" />
          )
        )}
      </button>
      {open && <PhotoViewer media={media} source={source} alt={alt} onClose={close} />}
    </>
  )
}

interface PhotoViewerProps extends PhotoProps {
  onClose: () => void
}

/** Full size over everything; Escape or the close button returns focus to the bubble. */
export function PhotoViewer({ media, source, alt, onClose }: PhotoViewerProps) {
  const { src, failed, onError } = usePhoto(media, source, 'full')
  const close = useRef<HTMLButtonElement>(null)

  useEffect(() => {
    close.current?.focus()
    // On the document, so Escape and Tab work even after a click on the photo moved focus off the button.
    function onKeyDown(event: globalThis.KeyboardEvent) {
      if (event.key === 'Escape') onClose()
      // The close button is the only control: Tab stays on it.
      if (event.key === 'Tab') {
        event.preventDefault()
        close.current?.focus()
      }
    }
    document.addEventListener('keydown', onKeyDown)
    return () => document.removeEventListener('keydown', onKeyDown)
  }, [onClose])

  // On <body>, not inside the message log: a live region would announce the viewer as a new message.
  return createPortal(
    <div
      role="dialog"
      aria-modal="true"
      aria-label={alt}
      tabIndex={-1}
      onClick={onClose}
      className="fixed inset-0 z-50 flex items-center justify-center bg-black/90 p-4"
    >
      <button
        ref={close}
        type="button"
        onClick={onClose}
        aria-label="Close photo"
        className="absolute top-3 right-3 rounded-full bg-white/15 px-3 py-1 text-xl text-white"
      >
        ×
      </button>
      {failed ? (
        <p className="text-white">Photo unavailable</p>
      ) : (
        src && (
          <img
            src={src}
            alt={alt}
            onError={onError}
            onClick={(e) => e.stopPropagation()}
            className="max-h-full max-w-full object-contain"
          />
        )
      )}
    </div>,
    document.body,
  )
}
