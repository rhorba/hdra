/**
 * Story 4.1: every photo is re-encoded in the browser before upload. Drawing it on a canvas applies the EXIF
 * orientation and drops all metadata (GPS included); scaling to {@link MAX_EDGE_PX} keeps it well under the server's
 * 5 MB cap. The output is always JPEG, so any format the browser can decode can be sent.
 */

export const MAX_EDGE_PX = 2_048
export const JPEG_QUALITY = 0.85
/** The server's limit (application.yml media.max-bytes). */
export const MAX_UPLOAD_BYTES = 5 * 1024 * 1024
/** Refuse absurd inputs before decoding them: a 50 MB file is not a phone photo. */
export const MAX_INPUT_BYTES = 50 * 1024 * 1024

export interface EncodedImage {
  blob: Blob
  w: number
  h: number
}

/** A photo that cannot be sent; `message` is shown to the user as is. */
export class ImageError extends Error {}

/** The size that fits inside `max` × `max` with the same aspect ratio; never enlarged, never below 1 px. */
export function fitWithin(w: number, h: number, max = MAX_EDGE_PX): { w: number; h: number } {
  const scale = Math.min(1, max / Math.max(w, h))
  return { w: Math.max(1, Math.round(w * scale)), h: Math.max(1, Math.round(h * scale)) }
}

/** The browser pieces, injectable because jsdom has neither image decoding nor a canvas. */
export interface CanvasDeps {
  decode(file: Blob): Promise<{ width: number; height: number; close(): void } & CanvasImageSource>
  draw(
    image: CanvasImageSource,
    w: number,
    h: number,
    type: string,
    quality: number,
  ): Promise<Blob | null>
}

export const browserCanvas: CanvasDeps = {
  // `from-image` applies the EXIF orientation, so the pixels are upright before metadata is dropped.
  decode: (file) => createImageBitmap(file, { imageOrientation: 'from-image' }),
  draw: (image, w, h, type, quality) => {
    const canvas = document.createElement('canvas')
    canvas.width = w
    canvas.height = h
    const ctx = canvas.getContext('2d')
    if (!ctx) return Promise.resolve(null)
    // JPEG has no alpha: a transparent PNG would turn black without a background.
    ctx.fillStyle = '#ffffff'
    ctx.fillRect(0, 0, w, h)
    ctx.drawImage(image, 0, 0, w, h)
    return new Promise((resolve) => canvas.toBlob(resolve, type, quality))
  },
}

export async function encodeImage(
  file: Blob,
  deps: CanvasDeps = browserCanvas,
): Promise<EncodedImage> {
  if (!file.type.startsWith('image/')) throw new ImageError('Only photos can be sent.')
  if (file.size > MAX_INPUT_BYTES) throw new ImageError('This photo is too large.')
  let bitmap: Awaited<ReturnType<CanvasDeps['decode']>>
  try {
    bitmap = await deps.decode(file)
  } catch {
    throw new ImageError("This photo can't be opened.")
  }
  try {
    const { w, h } = fitWithin(bitmap.width, bitmap.height)
    const blob = await deps.draw(bitmap, w, h, 'image/jpeg', JPEG_QUALITY)
    if (!blob) throw new ImageError("This photo can't be opened.")
    if (blob.size > MAX_UPLOAD_BYTES) throw new ImageError('This photo is too large.')
    return { blob, w, h }
  } finally {
    bitmap.close()
  }
}
