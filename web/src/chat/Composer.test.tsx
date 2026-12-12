import { fireEvent, render, screen, waitFor } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import { ImageError } from '../core/imageEncode'
import { MAX_BODY_CHARS } from '../core/outbox'
import { Composer } from './Composer'

function setup(onSend = vi.fn().mockResolvedValue(undefined)) {
  render(<Composer onSend={onSend} />)
  return {
    onSend,
    box: screen.getByRole('textbox', { name: 'Message' }),
    send: screen.getByRole('button', { name: 'Send' }),
  }
}

describe('Composer', () => {
  it('Enter sends and clears; Shift+Enter and IME composition do not send', () => {
    const { onSend, box } = setup()
    fireEvent.change(box, { target: { value: 'line one' } })
    fireEvent.keyDown(box, { key: 'Enter', shiftKey: true })
    fireEvent.keyDown(box, { key: 'Enter', isComposing: true })
    expect(onSend).not.toHaveBeenCalled()

    fireEvent.keyDown(box, { key: 'Enter' })
    expect(onSend).toHaveBeenCalledWith('line one')
    expect(box).toHaveValue('')
  })

  it('a blank message cannot be sent', () => {
    const { onSend, box, send } = setup()
    expect(send).toBeDisabled()
    fireEvent.change(box, { target: { value: '   ' } })
    fireEvent.keyDown(box, { key: 'Enter' })
    expect(send).toBeDisabled()
    expect(onSend).not.toHaveBeenCalled()
    expect(box).toHaveAttribute('maxLength', String(MAX_BODY_CHARS))
  })

  it('if queueing fails, the text comes back with an alert', async () => {
    const { box, send } = setup(vi.fn().mockRejectedValue(new RangeError('too long')))
    fireEvent.change(box, { target: { value: 'keep me' } })
    fireEvent.click(send)
    await waitFor(() => expect(box).toHaveValue('keep me'))
    expect(screen.getByRole('alert')).toHaveTextContent('Could not queue the message')
  })

  describe('photos (4.1)', () => {
    const png = (name = 'a.png') => new File(['x'], name, { type: 'image/png' })

    function photoSetup(onSendImage = vi.fn().mockResolvedValue(undefined)) {
      render(<Composer onSend={vi.fn().mockResolvedValue(undefined)} onSendImage={onSendImage} />)
      return {
        onSendImage,
        box: screen.getByRole('textbox', { name: 'Message' }),
        input: screen.getByTestId('photo-input') as HTMLInputElement,
      }
    }

    it('no attach button without a photo handler, and pasting an image then does nothing special', () => {
      setup()
      expect(screen.queryByRole('button', { name: 'Attach photo' })).toBeNull()
      const event = fireEvent.paste(screen.getByRole('textbox', { name: 'Message' }), {
        clipboardData: { files: [png()] },
      })
      expect(event).toBe(true)
    })

    it('the attach button opens the picker; every picked file is sent in order and the input resets', async () => {
      const { onSendImage, input } = photoSetup()
      const click = vi.spyOn(input, 'click')
      fireEvent.click(screen.getByRole('button', { name: 'Attach photo' }))
      expect(click).toHaveBeenCalled()

      const files = [png('a.png'), png('b.png')]
      fireEvent.change(input, { target: { files } })
      expect(input.value).toBe('')
      // One at a time, in the order picked.
      await waitFor(() => expect(onSendImage.mock.calls.map((c) => c[0])).toEqual(files))
    })

    it('a pasted image is sent as a photo; pasted text is left to the textarea', async () => {
      const { onSendImage, box } = photoSetup()
      expect(fireEvent.paste(box, { clipboardData: { files: [] } })).toBe(true)
      expect(onSendImage).not.toHaveBeenCalled()

      const image = png()
      const handled = fireEvent.paste(box, {
        clipboardData: { files: [new File(['t'], 't.txt', { type: 'text/plain' }), image] },
      })
      expect(handled).toBe(false)
      await waitFor(() => expect(onSendImage).toHaveBeenCalledWith(image))
    })

    it('shows why a photo cannot be sent, and a generic line for anything else', async () => {
      const onSendImage = vi
        .fn()
        .mockRejectedValueOnce(new ImageError('This photo is too large.'))
        .mockRejectedValueOnce(new Error('quota'))
      const { input } = photoSetup(onSendImage)

      fireEvent.change(input, { target: { files: [png()] } })
      expect(await screen.findByRole('alert')).toHaveTextContent('This photo is too large.')
      fireEvent.change(input, { target: { files: [png()] } })
      await waitFor(() =>
        expect(screen.getByRole('alert')).toHaveTextContent('Could not send the photo. Try again.'),
      )
    })
  })
})
