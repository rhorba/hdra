import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from '../core/api'
import type { SocketStatus } from '../core/chatSocket'
import type { StoredMessage } from '../core/db'
import { testClient } from '../test/client'
import { FakeSocket, conversation } from '../test/fakes'
import { ChatHome } from './ChatHome'

const DM = 'aaaaaaaaaaaaaaaaaaaaaaaa'
const FAMILY = 'bbbbbbbbbbbbbbbbbbbbbbbb'
const ME = 'youssef'

let t: ReturnType<typeof testClient>

function msg(
  conversationId: string,
  seq: number,
  senderId: string,
  body: string | null,
  ts = seq * 60_000,
): StoredMessage {
  return { conversationId, seq, senderId, clientMsgId: null, body, unreadable: body === null, ts }
}

async function seed() {
  await serve(
    conversation(DM, { peer: 'amina', updatedAt: '2026-01-01T00:00:00Z' }),
    conversation(FAMILY, {
      type: 'GROUP',
      title: 'Family',
      updatedAt: '2026-01-01T00:00:00Z',
      members: [
        { userId: ME, role: 'ADMIN', name: 'Youssef' },
        { userId: 'amina', role: 'MEMBER', name: 'Amina' },
        { userId: 'salma', role: 'MEMBER', name: 'Salma' },
      ],
    }),
  )
  await t.db.messages.bulkPut([
    msg(DM, 1, 'amina', 'salam', 1_000),
    msg(DM, 2, 'amina', 'labas?', 2_000),
    msg(FAMILY, 1, 'salma', 'dinner at 8', 5_000),
    msg(FAMILY, 2, ME, 'coming', 6_000),
  ])
  await t.db.cursors.bulkPut([
    { conversationId: DM, seq: 2 },
    { conversationId: FAMILY, seq: 2 },
  ])
  await t.db.readState.put({ conversationId: FAMILY, myLastReadSeq: 1, members: [] })
}

/** The conversations as both the local table and GET /conversations have them (a connect refreshes the table). */
async function serve(...list: ReturnType<typeof conversation>[]) {
  t.api.list = list
  await t.db.conversations.bulkPut(list)
}

/** Starts the real client over the FakeSocket and plays the server's auth answer. */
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

function show(status: SocketStatus = 'online') {
  return render(<ChatHome client={t.client} status={status} />)
}

function rows() {
  return within(screen.getByRole('navigation', { name: 'Conversations' })).getAllByRole('button', {
    name: /Amina|Family/,
  })
}

beforeEach(() => {
  FakeSocket.all = []
  t = testClient(ME)
})
afterEach(async () => {
  await t.cleanup()
})

describe('ConversationList', () => {
  it('lists conversations newest first, with the peer name or title, a preview and the unread count', async () => {
    await seed()
    show()

    await waitFor(() => expect(rows()).toHaveLength(2))
    const [first, second] = rows()
    expect(first).toHaveTextContent('Family')
    expect(first).toHaveTextContent('You: coming')
    expect(within(first).queryByText(/unread/)).toBeNull() // only my own message is above my read cursor
    expect(second).toHaveTextContent('Amina')
    expect(second).toHaveTextContent('labas?')
    expect(second).toHaveTextContent('2 unread')
  })

  it('shows an empty state with a way to start a chat', async () => {
    show()
    expect(await screen.findByText('No conversations yet.')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Start a chat' })).toBeInTheDocument()
    expect(screen.getByText('Pick a conversation, or start a chat.')).toBeInTheDocument()
  })
})

describe('ChatView', () => {
  it('opening a conversation shows its messages and reads them: READ goes out and the badge clears', async () => {
    await seed()
    const ws = await online()
    show()
    await waitFor(() => expect(rows()[1]).toHaveTextContent('2 unread'))

    fireEvent.click(rows()[1])

    const log = await screen.findByRole('log', { name: 'Messages' })
    await waitFor(() => expect(within(log).getByText('labas?')).toBeInTheDocument())
    expect(screen.getByRole('heading', { level: 2, name: 'Amina' })).toBeInTheDocument()
    await waitFor(() =>
      expect(ws.sent).toContainEqual({
        type: 'receipt',
        conversationId: DM,
        upToSeq: 2,
        kind: 'READ',
      }),
    )
    await waitFor(() => expect(rows()[1]).not.toHaveTextContent('unread'))
    expect(rows()[1]).toHaveAttribute('aria-current', 'true')
  })

  it('does not report READ while the tab is hidden, and does when it becomes visible', async () => {
    await seed()
    const ws = await online()
    const visibility = vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('hidden')
    show()
    await waitFor(() => expect(rows()).toHaveLength(2))
    fireEvent.click(rows()[1])
    await screen.findByText('labas?')
    await new Promise((r) => setTimeout(r, 30))
    expect(ws.sent.filter((f) => f.kind === 'READ')).toEqual([])

    visibility.mockReturnValue('visible')
    act(() => {
      document.dispatchEvent(new Event('visibilitychange'))
    })
    await waitFor(() => expect(ws.sent.filter((f) => f.kind === 'READ')).toHaveLength(1))
    visibility.mockRestore()
  })

  it('when a gap below the newest message fills, READ follows the cursor (3.3 review)', async () => {
    await serve(conversation(DM, { peer: 'amina' }))
    const ws = await online()
    await t.db.messages.bulkPut([msg(DM, 1, 'amina', 'one'), msg(DM, 3, 'amina', 'three')])
    await t.db.cursors.put({ conversationId: DM, seq: 1 })
    show()
    fireEvent.click(await screen.findByRole('button', { name: /Amina/ }))
    await waitFor(() =>
      expect(ws.sent).toContainEqual({
        type: 'receipt',
        conversationId: DM,
        upToSeq: 1,
        kind: 'READ',
      }),
    )

    // Seq 2 arrives live: the cursor jumps to 3 while the newest seq stays 3.
    act(() =>
      ws.receive({
        type: 'msg',
        conversationId: DM,
        seq: 2,
        senderId: 'amina',
        clientMsgId: 'm2',
        messageType: 'TEXT',
        body: 'two',
        serverTs: 2,
      }),
    )
    await waitFor(() =>
      expect(ws.sent).toContainEqual({
        type: 'receipt',
        conversationId: DM,
        upToSeq: 3,
        kind: 'READ',
      }),
    )
  })

  it('new messages scroll into view only when the reader is at the bottom or sent them', async () => {
    await serve(conversation(DM, { peer: 'amina' }))
    const ws = await online()
    const scroll = vi.fn()
    Element.prototype.scrollIntoView = scroll
    show()
    fireEvent.click(await screen.findByRole('button', { name: /Amina/ }))
    const log = await screen.findByRole('log')
    await waitFor(() => expect(scroll).toHaveBeenCalled())

    // Scrolled up to read history.
    Object.defineProperties(log, {
      scrollHeight: { configurable: true, value: 2_000 },
      clientHeight: { configurable: true, value: 500 },
      scrollTop: { configurable: true, value: 100 },
    })
    fireEvent.scroll(log)
    scroll.mockClear()
    act(() =>
      ws.receive({
        type: 'msg',
        conversationId: DM,
        seq: 1,
        senderId: 'amina',
        clientMsgId: 'm1',
        messageType: 'TEXT',
        body: 'while you scroll',
        serverTs: 1,
      }),
    )
    await within(log).findByText('while you scroll')
    expect(scroll).not.toHaveBeenCalled()

    const box = screen.getByRole('textbox', { name: 'Message' })
    fireEvent.change(box, { target: { value: 'mine' } })
    fireEvent.keyDown(box, { key: 'Enter' })
    await within(log).findByText('mine')
    await waitFor(() => expect(scroll).toHaveBeenCalled())
  })

  it('in a group, others carry their name and an unreadable message says so', async () => {
    await seed()
    await t.db.messages.put(msg(FAMILY, 3, 'amina', null))
    show()
    await waitFor(() => expect(rows()).toHaveLength(2))

    fireEvent.click(rows()[0])

    const log = await screen.findByRole('log')
    await waitFor(() => expect(within(log).getByText('dinner at 8')).toBeInTheDocument())
    expect(within(log).getByText('Salma')).toBeInTheDocument()
    expect(within(log).getByText('This message could not be decrypted.')).toBeInTheDocument()
  })

  it('a sent message goes pending → sent → delivered → read as the server answers', async () => {
    await serve(conversation(DM, { peer: 'amina' }))
    const ws = await online()
    show()
    fireEvent.click(await screen.findByRole('button', { name: /Amina/ }))
    const box = await screen.findByRole('textbox', { name: 'Message' })

    fireEvent.change(box, { target: { value: 'salam' } })
    fireEvent.keyDown(box, { key: 'Enter' })

    const log = await screen.findByRole('log')
    await waitFor(() => expect(within(log).getByText('Sending')).toBeInTheDocument())
    expect(box).toHaveValue('')
    expect(ws.sent).toContainEqual(
      expect.objectContaining({ type: 'send', body: 'salam', conversationId: DM }),
    )

    act(() => ws.receive({ type: 'ack', clientMsgId: 'c1', seq: 1, serverTs: 1_000 }))
    await waitFor(() => expect(within(log).getByText('Sent')).toBeInTheDocument())
    act(() =>
      ws.receive({
        type: 'receipt',
        conversationId: DM,
        userId: 'amina',
        upToSeq: 1,
        kind: 'DELIVERED',
      }),
    )
    await waitFor(() => expect(within(log).getByText('Delivered')).toBeInTheDocument())
    act(() =>
      ws.receive({
        type: 'receipt',
        conversationId: DM,
        userId: 'amina',
        upToSeq: 1,
        kind: 'READ',
      }),
    )
    await waitFor(() => expect(within(log).getByText('Read')).toBeInTheDocument())
    expect(within(log).getByText('Read').parentElement).toHaveClass('text-read')
  })

  it('a refused message offers a retry that sends it again', async () => {
    await serve(conversation(DM, { peer: 'amina' }))
    const ws = await online()
    show()
    fireEvent.click(await screen.findByRole('button', { name: /Amina/ }))
    const box = await screen.findByRole('textbox', { name: 'Message' })
    fireEvent.change(box, { target: { value: 'hello?' } })
    fireEvent.click(screen.getByRole('button', { name: 'Send' }))
    await screen.findByText('Sending')

    act(() => ws.receive({ type: 'error', clientMsgId: 'c1', code: 'INVALID' }))
    fireEvent.click(await screen.findByRole('button', { name: 'Not sent, tap to retry' }))

    await waitFor(() => expect(ws.sent.filter((f) => f.type === 'send')).toHaveLength(2))
    expect(await screen.findByText('Sending')).toBeInTheDocument()
  })

  it('back returns to the list', async () => {
    await seed()
    show()
    await waitFor(() => expect(rows()).toHaveLength(2))
    fireEvent.click(rows()[1])
    fireEvent.click(await screen.findByRole('button', { name: 'Back to conversations' }))
    expect(screen.getByText('Pick a conversation, or start a chat.')).toBeInTheDocument()
  })
})

describe('OfflineBanner', () => {
  it('shows the offline copy only while offline', () => {
    const view = show('offline')
    expect(screen.getByText("Offline, messages will send when you're back")).toBeInTheDocument()
    view.rerender(<ChatHome client={t.client} status="online" />)
    expect(screen.queryByText(/messages will send/)).toBeNull()
  })
})

describe('NewChatDialog', () => {
  it('searches from two letters and opens the direct conversation picked', async () => {
    t.api.users = [
      { id: 'amina', name: 'Amina Test' },
      { id: 'salma', name: 'Salma' },
    ]
    show()
    const opener = await screen.findByRole('button', { name: 'Start a chat' })
    opener.focus()
    fireEvent.click(opener)

    const dialog = screen.getByRole('dialog', { name: 'Start a chat' })
    const search = within(dialog).getByLabelText('Search people by name')
    expect(search).toHaveFocus()
    fireEvent.change(search, { target: { value: 'a' } })
    expect(within(dialog).getByText('Type at least 2 letters.')).toBeInTheDocument()

    fireEvent.change(search, { target: { value: 'am' } })
    fireEvent.click(await within(dialog).findByRole('button', { name: 'Amina Test' }))

    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    expect(t.api.started).toEqual(['amina'])
    const heading = await screen.findByRole('heading', { level: 2, name: 'Amina' })
    expect(heading).toHaveFocus() // the opener may be hidden on narrow screens
    expect(t.api.searches).toEqual(['am'])
  })

  it('says when nobody matches or search fails, shows the server reason on a failed start, and Escape closes', async () => {
    t.api.users = [{ id: 'ghost', name: 'Ghost' }]
    show()
    const opener = await screen.findByRole('button', { name: 'Start a chat' })
    opener.focus()
    fireEvent.click(opener)
    const dialog = screen.getByRole('dialog')
    const search = within(dialog).getByLabelText('Search people by name')

    fireEvent.change(search, { target: { value: 'zz' } })
    expect(await within(dialog).findByText('Nobody found.')).toBeInTheDocument()

    t.api.searchUsers = async () => {
      throw new Error('down')
    }
    fireEvent.change(search, { target: { value: 'zzz' } })
    expect(await within(dialog).findByText('Search is unavailable right now.')).toBeInTheDocument()

    t.api.searchUsers = async () => [{ id: 'ghost', name: 'Ghost' }]
    t.api.failNext = new ApiError(400, 'Unknown users: ghost.')
    fireEvent.change(search, { target: { value: 'gh' } })
    fireEvent.click(await within(dialog).findByRole('button', { name: 'Ghost' }))
    expect(await within(dialog).findByRole('alert')).toHaveTextContent('Unknown users: ghost.')

    t.api.failNext = new Error('network')
    fireEvent.click(within(dialog).getByRole('button', { name: 'Ghost' }))
    await waitFor(() =>
      expect(within(dialog).getByRole('alert')).toHaveTextContent(
        'Could not start the chat. Try again.',
      ),
    )

    fireEvent.keyDown(search, { key: 'Escape' })
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(opener).toHaveFocus()
  })

  it('Tab stays inside the dialog', async () => {
    show()
    fireEvent.click(await screen.findByRole('button', { name: 'Start a chat' }))
    const dialog = screen.getByRole('dialog')
    const close = within(dialog).getByRole('button', { name: 'Close' })
    const search = within(dialog).getByLabelText('Search people by name')

    search.focus()
    fireEvent.keyDown(search, { key: 'Tab' })
    expect(close).toHaveFocus()
    fireEvent.keyDown(close, { key: 'Tab', shiftKey: true })
    expect(search).toHaveFocus()
    fireEvent.keyDown(search, { key: 'a' })
    expect(search).toHaveFocus()
  })

  it('the close button closes it', async () => {
    show()
    fireEvent.click(await screen.findByRole('button', { name: 'Start a chat' }))
    fireEvent.click(screen.getByRole('button', { name: 'Close' }))
    expect(screen.queryByRole('dialog')).toBeNull()
  })
})
