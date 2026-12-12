import { describe, expect, it, vi } from 'vitest'
import {
  ImageError,
  JPEG_QUALITY,
  MAX_INPUT_BYTES,
  MAX_UPLOAD_BYTES,
  browserCanvas,
  encodeImage,
  fitWithin,
  type CanvasDeps,
} from './imageEncode'

function deps(width: number, height: number, out: Blob | null = new Blob(['jpeg'])) {
  const close = vi.fn()
  const fake = {
    decode: vi.fn().mockResolvedValue({ width, height, close }),
    draw: vi.fn().mockResolvedValue(out),
  }
  return { fake: fake as unknown as CanvasDeps & typeof fake, close }
}

const photo = (type = 'image/heic', size = 10) => new Blob([new Uint8Array(size)], { type })

describe('fitWithin', () => {
  it('scales the long edge down to the limit, keeping the ratio, and never enlarges', () => {
    expect(fitWithin(4032, 3024)).toEqual({ w: 2048, h: 1536 })
    expect(fitWithin(3024, 4032)).toEqual({ w: 1536, h: 2048 })
    expect(fitWithin(800, 600)).toEqual({ w: 800, h: 600 })
    expect(fitWithin(10_000, 1)).toEqual({ w: 2048, h: 1 })
  })
})

describe('encodeImage', () => {
  it('re-encodes any decodable photo to JPEG at the fitted size and frees the bitmap', async () => {
    const { fake, close } = deps(4000, 3000)

    const encoded = await encodeImage(photo(), fake)

    expect(encoded).toMatchObject({ w: 2048, h: 1536 })
    expect(fake.draw).toHaveBeenCalledWith(
      expect.anything(),
      2048,
      1536,
      'image/jpeg',
      JPEG_QUALITY,
    )
    expect(close).toHaveBeenCalled()
  })

  it('refuses what is not an image, or too big to be a photo, without decoding it', async () => {
    const { fake } = deps(10, 10)
    await expect(encodeImage(photo('application/pdf'), fake)).rejects.toThrow('Only photos')
    await expect(encodeImage(photo('image/png', MAX_INPUT_BYTES + 1), fake)).rejects.toThrow(
      ImageError,
    )
    expect(fake.decode).not.toHaveBeenCalled()
  })

  it('reports a photo the browser cannot open', async () => {
    const { fake } = deps(10, 10, null)
    await expect(encodeImage(photo(), fake)).rejects.toThrow("can't be opened")
    fake.decode.mockRejectedValue(new Error('bad'))
    await expect(encodeImage(photo(), fake)).rejects.toThrow("can't be opened")
  })

  it('refuses an encoded photo still over the server cap', async () => {
    const { fake, close } = deps(10, 10, new Blob([new Uint8Array(MAX_UPLOAD_BYTES + 1)]))
    await expect(encodeImage(photo(), fake)).rejects.toThrow('too large')
    expect(close).toHaveBeenCalled()
  })
})

describe('browserCanvas', () => {
  it('decodes with the EXIF orientation applied', async () => {
    const create = vi.fn().mockResolvedValue('bitmap')
    vi.stubGlobal('createImageBitmap', create)
    const file = photo()
    await browserCanvas.decode(file)
    expect(create).toHaveBeenCalledWith(file, { imageOrientation: 'from-image' })
    vi.unstubAllGlobals()
  })

  it('draws on a white background and asks for a JPEG blob', async () => {
    const ctx = { fillStyle: '', fillRect: vi.fn(), drawImage: vi.fn() }
    const out = new Blob(['x'])
    const canvas = {
      width: 0,
      height: 0,
      getContext: () => ctx,
      toBlob: (cb: (b: Blob) => void, type: string, q: number) => {
        expect([type, q]).toEqual(['image/jpeg', 0.85])
        cb(out)
      },
    }
    const spy = vi.spyOn(document, 'createElement').mockReturnValue(canvas as never)

    expect(await browserCanvas.draw('img' as never, 30, 20, 'image/jpeg', 0.85)).toBe(out)
    expect([canvas.width, canvas.height, ctx.fillStyle]).toEqual([30, 20, '#ffffff'])
    expect(ctx.fillRect).toHaveBeenCalledWith(0, 0, 30, 20)
    expect(ctx.drawImage).toHaveBeenCalledWith('img', 0, 0, 30, 20)

    canvas.getContext = () => null as never
    expect(await browserCanvas.draw('img' as never, 1, 1, 'image/jpeg', 0.85)).toBeNull()
    spy.mockRestore()
  })
})
