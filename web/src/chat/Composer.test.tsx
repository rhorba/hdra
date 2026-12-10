import { fireEvent, render, screen, waitFor } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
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
})
