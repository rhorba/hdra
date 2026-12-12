import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import type { StoredMessage } from '../core/db'
import { testClient } from '../test/client'
import { FakeSocket, conversation } from '../test/fakes'
import { ChatHome } from './ChatHome'

const DM = 'aaaaaaaaaaaaaaaaaaaaaaaa'
const ME = 'youssef'
const PHOTO = { id: 'p1', mime: 'image/jpeg', size: 99, w: 1600, h: 1200 }

let t: ReturnType<typeof testClient>

beforeEach(() => {
  FakeSocket.all = []
  t = testClient(ME)
})
afterEach(async () => {
  await t.cleanup()
})

async function online() {
  t.client.start()
  await waitFor(() => expect(FakeSocket.all.length).toBeGreaterThan(0))
  const ws = FakeSocket.latest()
  act(() => {
    ws.open()
    ws.receive({ type: 'authenticated', userId: ME })
  })
  return ws
}

async function openChat(messages: StoredMessage[] = []) {
  const dm = conversation(DM, { peer: 'amina' })
  t.api.list = [dm]
  await t.db.conversations.put(dm)
  await t.db.messages.bulkPut(messages)
  render(<ChatHome client={t.client} status="online" />)
  fireEvent.click(await screen.findByRole('button', { name: /Amina/ }))
  return screen.findByRole('log')
}

function photoFrom(senderId: string, seq = 1): StoredMessage {
  return {
    conversationId: DM,
    seq,
    senderId,
    clientMsgId: null,
    body: null,
    unreadable: false,
    ts: 60_000,
    media: PHOTO,
  }
}

describe('Photos in a chat (4.1)', () => {
  it('an attached photo uploads with progress, goes out as IMAGE, and stays on the local preview once acked', async () => {
    const ws = await online()
    const log = await openChat()

    fireEvent.change(screen.getByTestId('photo-input'), {
      target: { files: [new File(['jpeg'], 'cat.jpg', { type: 'image/jpeg' })] },
    })
    const bar = await within(log).findByRole('progressbar', { name: 'Uploading photo' })
    expect(within(log).getByAltText('Photo being sent')).toHaveAttribute('src', 'blob:local-1')
    await waitFor(() => expect(t.puts).toHaveLength(1))
    expect(t.api.presigns).toEqual([{ conversationId: DM, mime: 'image/jpeg', size: 4 }])

    act(() => t.puts[0].progress(0.5))
    expect(bar).toHaveAttribute('aria-valuenow', '50')

    act(() => t.puts[0].resolve())
    await waitFor(() =>
      expect(ws.sent).toContainEqual({
        type: 'send',
        clientMsgId: 'c1',
        conversationId: DM,
        messageType: 'IMAGE',
        mediaId: 'm1',
        w: 800,
        h: 600,
      }),
    )
    await waitFor(() => expect(within(log).queryByRole('progressbar')).toBeNull())
    expect(within(log).getByText('Sending')).toBeInTheDocument()

    act(() => ws.receive({ type: 'ack', clientMsgId: 'c1', seq: 1, serverTs: 1_000 }))
    await waitFor(() => expect(within(log).getByText('Sent')).toBeInTheDocument())
    expect(within(log).getByAltText('Your photo')).toHaveAttribute('src', 'blob:local-1')
    // Shown from the local copy: the server was never asked for it.
    expect(t.api.mediaCalls).toEqual([])
  })

  it('a failed upload offers retry, which uploads again, and remove', async () => {
    await online()
    const log = await openChat()
    const pick = () =>
      fireEvent.change(screen.getByTestId('photo-input'), {
        target: { files: [new File(['jpeg'], 'cat.jpg', { type: 'image/jpeg' })] },
      })

    pick()
    await waitFor(() => expect(t.puts).toHaveLength(1))
    act(() => t.puts[0].reject(new Error('offline')))
    fireEvent.click(await within(log).findByRole('button', { name: 'Not sent, tap to retry' }))
    await waitFor(() => expect(t.puts).toHaveLength(2))
    expect(t.api.presigns).toHaveLength(2)

    act(() => t.puts[1].reject(new Error('offline')))
    fireEvent.click(await within(log).findByRole('button', { name: 'Remove' }))
    await waitFor(() => expect(within(log).queryByAltText('Photo being sent')).toBeNull())
  })

  it("a peer's photo shows its thumbnail at a fixed size; a tap opens the full image, Escape closes it", async () => {
    const log = await openChat([photoFrom('amina')])

    const thumb = await within(log).findByAltText('Photo from Amina')
    await waitFor(() => expect(thumb).toHaveAttribute('src', 'https://s3.test/p1/thumb'))
    const open = within(log).getByRole('button', { name: 'Photo from Amina, open full size' })
    // 1600 × 1200 fits 240 wide: the box is known before the image loads.
    expect(open).toHaveStyle({ width: '240px', height: '180px' })

    fireEvent.click(open)
    const viewer = await screen.findByRole('dialog', { name: 'Photo from Amina' })
    await waitFor(() =>
      expect(within(viewer).getByAltText('Photo from Amina')).toHaveAttribute(
        'src',
        'https://s3.test/p1/full',
      ),
    )
    const close = within(viewer).getByRole('button', { name: 'Close photo' })
    expect(close).toHaveFocus()
    fireEvent.keyDown(viewer, { key: 'Tab' })
    expect(close).toHaveFocus()

    fireEvent.keyDown(viewer, { key: 'Escape' })
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(open).toHaveFocus()
    expect(t.api.mediaCalls).toEqual([`${DM}/p1/thumb`, `${DM}/p1/full`])
  })

  it('the viewer closes from the close button or a click outside the photo, not on the photo', async () => {
    const log = await openChat([photoFrom(ME)])
    const open = await within(log).findByRole('button', { name: 'Your photo, open full size' })

    fireEvent.click(open)
    let viewer = await screen.findByRole('dialog')
    const full = await within(viewer).findByAltText('Your photo')
    fireEvent.click(full)
    expect(screen.getByRole('dialog')).toBeInTheDocument()
    fireEvent.click(viewer)
    expect(screen.queryByRole('dialog')).toBeNull()

    fireEvent.click(open)
    viewer = await screen.findByRole('dialog')
    fireEvent.click(within(viewer).getByRole('button', { name: 'Close photo' }))
    expect(screen.queryByRole('dialog')).toBeNull()
  })

  it('a thumbnail that fails to load falls back to the full image, then says the photo is unavailable', async () => {
    const log = await openChat([photoFrom('amina')])
    const thumb = await within(log).findByAltText('Photo from Amina')
    await waitFor(() => expect(thumb).toHaveAttribute('src', 'https://s3.test/p1/thumb'))

    fireEvent.error(thumb)
    await waitFor(() =>
      expect(within(log).getByAltText('Photo from Amina')).toHaveAttribute(
        'src',
        'https://s3.test/p1/full',
      ),
    )
    fireEvent.error(within(log).getByAltText('Photo from Amina'))
    expect(await within(log).findByText('Photo unavailable')).toBeInTheDocument()
    expect(within(log).getByRole('button', { name: /open full size/ })).toBeDisabled()
  })

  it('when the thumbnail URL cannot be had it asks for the full image, and says unavailable if that fails too', async () => {
    const asked: string[] = []
    t.api.mediaUrl = (_c, _m, variant) => {
      asked.push(variant)
      return Promise.reject(new Error('404'))
    }
    const log = await openChat([photoFrom('amina')])
    expect(await within(log).findByText('Photo unavailable')).toBeInTheDocument()
    expect(asked).toEqual(['thumb', 'full'])
  })

  it('the viewer sits outside the message log, and Escape works after a click on the photo', async () => {
    const log = await openChat([photoFrom('amina')])
    fireEvent.click(await within(log).findByRole('button', { name: /open full size/ }))
    const viewer = await screen.findByRole('dialog')
    expect(log.contains(viewer)).toBe(false)

    const full = await within(viewer).findByAltText('Photo from Amina')
    fireEvent.click(full)
    fireEvent.keyDown(document.body, { key: 'Tab' })
    expect(within(viewer).getByRole('button', { name: 'Close photo' })).toHaveFocus()
    fireEvent.keyDown(document.body, { key: 'Escape' })
    expect(screen.queryByRole('dialog')).toBeNull()
  })
})
