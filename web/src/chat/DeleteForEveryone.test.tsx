import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { ApiError } from '../core/api'
import type { StoredMessage } from '../core/db'
import { deferred, FakeSocket, conversation } from '../test/fakes'
import { testClient } from '../test/client'
import { ChatHome } from './ChatHome'

const DM = 'aaaaaaaaaaaaaaaaaaaaaaaa'
const ME = 'youssef'
const PHOTO = { id: 'p1', mime: 'image/jpeg', size: 99, w: 800, h: 600 }

let t: ReturnType<typeof testClient>

beforeEach(() => {
  FakeSocket.all = []
  t = testClient(ME)
})
afterEach(async () => {
  await t.cleanup()
})

function msg(seq: number, senderId: string, overrides: Partial<StoredMessage> = {}): StoredMessage {
  return {
    conversationId: DM,
    seq,
    senderId,
    clientMsgId: `c-${seq}`,
    type: 'TEXT',
    body: `m${seq}`,
    unreadable: false,
    ts: Date.now() - 60_000,
    ...overrides,
  }
}

function event(seq: number, targetSeq: number, senderId: string): StoredMessage {
  return msg(seq, senderId, {
    type: 'DELETE',
    body: null,
    targetSeq,
    clientMsgId: `delete:${targetSeq}`,
  })
}

async function seed(messages: StoredMessage[], myLastReadSeq: number | null = null) {
  const dm = conversation(DM, { peer: 'amina' })
  t.api.list = [dm]
  await t.db.conversations.put(dm)
  await t.db.messages.bulkPut(messages)
  await t.db.cursors.put({ conversationId: DM, seq: messages.at(-1)?.seq ?? 0 })
  await t.db.readState.put({ conversationId: DM, myLastReadSeq, members: [] })
}

function listRow() {
  return within(screen.getByRole('navigation', { name: 'Conversations' })).getByRole('button', {
    name: /Amina/,
  })
}

async function openChat() {
  render(<ChatHome client={t.client} status="online" />)
  fireEvent.click(await screen.findByRole('button', { name: /Amina/ }))
  return screen.findByRole('log')
}

/** The bubble (list item) that holds this text. */
function bubbleOf(log: HTMLElement, text: string) {
  return within(log).getByText(text).closest('li') as HTMLElement
}

describe('Deleted messages in the list (4.4)', () => {
  it('a deleted newest message is the preview; a DELETE event is never the preview', async () => {
    await seed([
      msg(1, 'amina'),
      msg(2, 'amina', { deleted: true, body: null }),
      event(3, 2, 'amina'),
    ])
    render(<ChatHome client={t.client} status="online" />)

    await waitFor(() => expect(listRow()).toHaveTextContent('This message was deleted'))
  })

  it('events and tombstones never count as unread', async () => {
    await seed(
      [
        msg(1, 'amina'),
        msg(2, 'amina', { deleted: true, body: null }),
        event(3, 2, 'amina'),
        msg(4, 'amina'),
      ],
      0,
    )
    render(<ChatHome client={t.client} status="online" />)

    await waitFor(() => expect(listRow()).toHaveTextContent('2 unread'))
    expect(listRow()).toHaveTextContent('m4')
  })
})

describe('Deleted messages in a chat (4.4)', () => {
  it('a tombstone is muted italic "This message was deleted", distinct from an undecryptable one, without its photo', async () => {
    await seed([
      msg(1, 'amina', { deleted: true, body: null, type: 'IMAGE' }),
      msg(2, 'amina', { body: null, unreadable: true }),
      msg(3, ME, { deleted: true, body: null }),
      event(4, 3, ME),
    ])
    const log = await openChat()

    const theirs = await within(log).findAllByText('This message was deleted')
    expect(theirs).toHaveLength(2)
    expect(theirs[0]).toHaveClass('italic', 'text-muted')
    expect(theirs[1]).toHaveClass('italic', 'text-on-own-muted')
    expect(within(log).getByText('This message could not be decrypted.')).toBeInTheDocument()
    expect(within(log).queryByRole('img')).toBeNull()
    expect(within(log).queryByRole('button', { name: /photo/ })).toBeNull()
    // The DELETE event never shows as a bubble: three rows (the scroll anchor is hidden).
    expect(within(log).getAllByRole('listitem')).toHaveLength(3)
    // My tombstone keeps its time and ticks, and offers no action.
    const mine = theirs[1].closest('li') as HTMLElement
    expect(within(mine).queryByRole('button')).toBeNull()
    expect(within(mine).getByText('Sent')).toBeInTheDocument()
  })

  it('a live DELETE event turns the open bubble into a tombstone and drops its photo', async () => {
    await seed([msg(1, 'amina', { type: 'IMAGE', body: null, media: PHOTO })])
    t.client.start()
    await waitFor(() => expect(FakeSocket.all.length).toBeGreaterThan(0))
    const ws = FakeSocket.latest()
    act(() => {
      ws.open()
      ws.receive({ type: 'authenticated', userId: ME })
    })
    const log = await openChat()
    expect(await within(log).findByRole('button', { name: /Photo from Amina/ })).toBeInTheDocument()

    act(() =>
      ws.receive({
        type: 'msg',
        conversationId: DM,
        seq: 2,
        senderId: 'amina',
        clientMsgId: 'delete:1',
        messageType: 'DELETE',
        body: '',
        serverTs: Date.now(),
        targetSeq: 1,
      }),
    )

    expect(await within(log).findByText('This message was deleted')).toBeInTheDocument()
    expect(within(log).queryByRole('button', { name: /Photo from Amina/ })).toBeNull()
  })
})

describe('Delete for everyone action (4.4)', () => {
  it('is offered only on my own TEXT or IMAGE message under an hour old, not deleted, not queued', async () => {
    const old = Date.now() - 2 * 3_600_000
    await seed([
      msg(1, ME, { body: 'mine text' }),
      msg(2, ME, { type: 'IMAGE', body: null, media: PHOTO }),
      msg(3, 'amina', { body: 'theirs' }),
      msg(4, ME, { body: 'too old', ts: old }),
      msg(5, ME, { body: 'system', type: 'SYSTEM' }),
    ])
    await t.db.outbox.put({
      clientMsgId: 'q1',
      conversationId: DM,
      body: 'queued',
      createdAt: Date.now(),
      state: 'pending',
    })
    const log = await openChat()
    await within(log).findByText('queued')

    expect(within(log).getAllByRole('button', { name: 'Delete for everyone' })).toHaveLength(2)
    expect(within(bubbleOf(log, 'mine text')).getByRole('button', { name: 'Delete for everyone' }))
    for (const text of ['theirs', 'too old', 'system', 'queued']) {
      expect(within(bubbleOf(log, text)).queryByRole('button', { name: /Delete/ })).toBeNull()
    }
  })

  it('asks to confirm; Cancel and Escape back out without calling the server, focus returns', async () => {
    await seed([msg(1, ME, { body: 'oops' })])
    const log = await openChat()
    const open = await within(log).findByRole('button', { name: 'Delete for everyone' })

    fireEvent.click(open)
    const confirm = within(log).getByRole('group', { name: 'Delete for everyone?' })
    expect(within(confirm).getByRole('button', { name: 'Cancel' })).toHaveFocus()
    fireEvent.click(within(confirm).getByRole('button', { name: 'Cancel' }))
    await waitFor(() =>
      expect(within(log).getByRole('button', { name: 'Delete for everyone' })).toHaveFocus(),
    )

    fireEvent.click(within(log).getByRole('button', { name: 'Delete for everyone' }))
    fireEvent.keyDown(within(log).getByRole('group', { name: 'Delete for everyone?' }), {
      key: 'Escape',
    })
    expect(within(log).queryByRole('group')).toBeNull()
    await waitFor(() =>
      expect(within(log).getByRole('button', { name: 'Delete for everyone' })).toHaveFocus(),
    )
    expect(t.api.deletes).toEqual([])
  })

  it('confirming shows a pending state, then the tombstone once the server says 204', async () => {
    await seed([msg(1, ME, { body: 'oops' })])
    const answer = deferred<void>()
    t.api.deleteAnswers.push(answer.promise)
    const log = await openChat()

    fireEvent.click(await within(log).findByRole('button', { name: 'Delete for everyone' }))
    fireEvent.click(within(log).getByRole('button', { name: 'Delete' }))

    expect(await within(log).findByText('Deleting…')).toBeInTheDocument()
    // While the server answers, focus stays on the action rather than falling to the page.
    await waitFor(() => expect(document.activeElement).toBe(within(log).getByText('Deleting…')))
    expect(within(log).getByText('oops')).toBeInTheDocument()
    expect(t.api.deletes).toEqual([`${DM}/1`])
    await act(async () => answer.resolve())

    expect(await within(log).findByText('This message was deleted')).toBeInTheDocument()
    expect(within(log).queryByText('oops')).toBeNull()
    expect(within(log).queryByRole('button', { name: /Delete/ })).toBeNull()
    // Focus does not fall to the page: it lands on the bubble that was deleted.
    await waitFor(() =>
      expect(document.activeElement).toBe(
        within(log).getByText('This message was deleted').closest('li'),
      ),
    )
  })

  it.each([
    [new ApiError(409, 'Too old.'), 'This message can no longer be deleted.'],
    [new ApiError(403, null), 'Could not delete this message.'],
    [new ApiError(404, null), 'Could not delete this message.'],
    [new TypeError('Failed to fetch'), 'Could not delete right now. Try again.'],
  ])('%s shows its message and marks nothing deleted', async (error, text) => {
    await seed([msg(1, ME, { body: 'oops' })])
    t.api.deleteAnswers.push(error)
    const log = await openChat()

    fireEvent.click(await within(log).findByRole('button', { name: 'Delete for everyone' }))
    fireEvent.click(within(log).getByRole('button', { name: 'Delete' }))

    expect(await within(log).findByRole('alert')).toHaveTextContent(text)
    expect(within(log).getByText('oops')).toBeInTheDocument()
    // Focus goes back to the action, so the keyboard user can try again from where they were.
    await waitFor(() =>
      expect(within(log).getByRole('button', { name: 'Delete for everyone' })).toHaveFocus(),
    )
    expect((await t.db.messages.get([DM, 1]))?.deleted).toBeUndefined()
    // The action is still there to try again.
    expect(within(log).getByRole('button', { name: 'Delete for everyone' })).toBeInTheDocument()
  })

  it('a busy server (503 then 429) is retried once after Retry-After, then asks to try again', async () => {
    await seed([msg(1, ME, { body: 'oops' })])
    t.api.deleteAnswers.push(new ApiError(503, null, 10), new ApiError(429, null, 10))
    const log = await openChat()

    fireEvent.click(await within(log).findByRole('button', { name: 'Delete for everyone' }))
    fireEvent.click(within(log).getByRole('button', { name: 'Delete' }))

    expect(await within(log).findByRole('alert')).toHaveTextContent(
      'Could not delete right now. Try again.',
    )
    expect(t.api.deletes).toHaveLength(2)
    expect((await t.db.messages.get([DM, 1]))?.deleted).toBeUndefined()
    await waitFor(() =>
      expect(within(log).getByRole('button', { name: 'Delete for everyone' })).toHaveFocus(),
    )
  })

  it('is a native, focusable button, so the keyboard reaches it', async () => {
    await seed([msg(1, ME, { body: 'oops' })])
    const log = await openChat()
    const open = await within(log).findByRole('button', { name: 'Delete for everyone' })

    expect(open.tagName).toBe('BUTTON')
    expect(open).not.toHaveAttribute('tabindex', '-1')
    open.focus()
    expect(open).toHaveFocus()
  })
})
