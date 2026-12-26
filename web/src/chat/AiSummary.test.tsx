import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { ApiError, type ConversationView, type SummaryResult } from '../core/api'
import type { StoredMessage } from '../core/db'
import { AI_SUMMARY } from '../core/flags'
import { conversation, deferred, FakeSocket } from '../test/fakes'
import { testClient } from '../test/client'
import { ENABLE_COPY, SWITCH_FAILED } from './AiSummarySetting'
import { ChatHome } from './ChatHome'

const GROUP = 'bbbbbbbbbbbbbbbbbbbbbbbb'
const ME = 'youssef'

let t: ReturnType<typeof testClient>

beforeEach(() => {
  FakeSocket.all = []
  t = testClient(ME)
})
afterEach(async () => {
  await t.cleanup()
})

function msg(seq: number, senderId = 'amina'): StoredMessage {
  return {
    conversationId: GROUP,
    seq,
    senderId,
    clientMsgId: `c-${seq}`,
    type: 'TEXT',
    body: `m${seq}`,
    unreadable: false,
    ts: Date.now() - 60_000,
  }
}

function group(
  options: { role?: 'ADMIN' | 'MEMBER'; summaryEnabled?: boolean; type?: 'GROUP' | 'DIRECT' } = {},
) {
  return conversation(GROUP, {
    type: options.type ?? 'GROUP',
    title: options.type === 'DIRECT' ? null : 'Family',
    summaryEnabled: options.summaryEnabled,
    members: [
      { userId: ME, role: options.role ?? 'MEMBER', name: 'Youssef' },
      { userId: 'amina', role: 'ADMIN', name: 'Amina' },
    ],
  })
}

/** `count` messages from amina after seq `readSeq`, which I have read up to. */
async function seed(c: ConversationView, count = 0, readSeq = 0, flags: string[] = [AI_SUMMARY]) {
  t.api.list = [c]
  await t.db.conversations.put(c)
  const messages = Array.from({ length: readSeq + count }, (_, i) => msg(i + 1))
  await t.db.messages.bulkPut(messages)
  await t.db.cursors.put({ conversationId: GROUP, seq: messages.length })
  await t.db.readState.put({ conversationId: GROUP, myLastReadSeq: readSeq, members: [] })
  t.api.flagList = flags
  await t.client.flags.refresh()
}

async function openGroup(name = /Family|Amina/) {
  render(<ChatHome client={t.client} status="online" />)
  // A cold first render under a loaded test run can take longer than findBy's default second.
  fireEvent.click(await screen.findByRole('button', { name }, { timeout: 5_000 }))
  return screen.findByRole('log', {}, { timeout: 5_000 })
}

/** Story 7.1: the switch is in the group's info panel. */
async function openPanel() {
  fireEvent.click(within(header()).getByRole('button', { name: 'Family' }))
  return screen.findByRole('complementary', { name: 'Group info' })
}

function header() {
  return screen
    .getByRole('heading', { level: 2, name: /Family|Amina/ })
    .closest('header') as HTMLElement
}

const pill = (n: number) => screen.queryByRole('button', { name: `✨ Summarise ${n} unread` })

describe('AI summaries switch in the group panel, badge in the header (5.2)', () => {
  it('a member who is not admin sees the badge but never the switch', async () => {
    await seed(group({ summaryEnabled: true }))
    await openGroup()

    expect(within(header()).getByText('AI summaries on')).toBeInTheDocument()
    await openPanel()
    expect(screen.queryByRole('switch')).toBeNull()
  })

  it('no badge while the group is not opted in', async () => {
    await seed(group({ role: 'ADMIN' }))
    await openGroup()
    await openPanel()

    expect(await screen.findByRole('switch', { name: 'AI summaries' })).toHaveAttribute(
      'aria-checked',
      'false',
    )
    expect(screen.queryByText('AI summaries on')).toBeNull()
  })

  it('a direct conversation has neither', async () => {
    await seed(group({ type: 'DIRECT', role: 'ADMIN', summaryEnabled: true }), 40)
    await openGroup(/Amina/)

    expect(screen.queryByRole('switch')).toBeNull()
    expect(screen.queryByText('AI summaries on')).toBeNull()
    expect(pill(40)).toBeNull()
  })

  it('an admin turns it on after confirming in an in-app dialog; the stored row follows', async () => {
    await seed(group({ role: 'ADMIN' }), 0, 0, []) // the switch does not depend on my own flag
    await openGroup()
    await openPanel()
    const toggle = await screen.findByRole('switch', { name: 'AI summaries' })

    fireEvent.click(toggle)
    const dialog = screen.getByRole('dialog', { name: 'Turn on AI summaries' })
    expect(dialog).toHaveTextContent(ENABLE_COPY)
    expect(t.api.settings).toEqual([])
    expect(within(dialog).getByRole('button', { name: 'Cancel' })).toHaveFocus()

    fireEvent.click(within(dialog).getByRole('button', { name: 'Turn on' }))

    expect(screen.queryByRole('dialog')).toBeNull()
    await waitFor(() => expect(toggle).toHaveAttribute('aria-checked', 'true'))
    expect(t.api.settings).toEqual([`${GROUP}=true`])
    await waitFor(async () =>
      expect((await t.db.conversations.get(GROUP))?.summaryEnabled).toBe(true),
    )
    expect(await within(header()).findByText('AI summaries on')).toBeInTheDocument()
  })

  it('keeps the keyboard focus on the switch while the change is saved', async () => {
    await seed(group({ role: 'ADMIN' }))
    const answer = deferred<void>()
    t.api.settingAnswers = [answer.promise]
    await openGroup()
    await openPanel()
    const toggle = await screen.findByRole('switch', { name: 'AI summaries' })

    fireEvent.click(toggle)
    fireEvent.click(screen.getByRole('button', { name: 'Turn on' }))
    expect(toggle).toHaveFocus()
    expect(toggle).toHaveAttribute('aria-disabled', 'true')

    await act(async () => answer.resolve())
    await waitFor(() => expect(toggle).toHaveAttribute('aria-disabled', 'false'))
    expect(toggle).toHaveFocus()
    expect(toggle).toHaveAttribute('aria-checked', 'true')
  })

  it('cancel or Escape leaves it off and asks the server nothing', async () => {
    await seed(group({ role: 'ADMIN' }))
    await openGroup()
    await openPanel()
    const toggle = await screen.findByRole('switch', { name: 'AI summaries' })

    fireEvent.click(toggle)
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }))
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(toggle).toHaveFocus()

    fireEvent.click(toggle)
    fireEvent.keyDown(screen.getByRole('dialog'), { key: 'Escape' })
    expect(screen.queryByRole('dialog')).toBeNull()

    expect(toggle).toHaveAttribute('aria-checked', 'false')
    expect(t.api.settings).toEqual([])
  })

  it('Tab stays inside the dialog', async () => {
    await seed(group({ role: 'ADMIN' }))
    await openGroup()
    await openPanel()
    fireEvent.click(await screen.findByRole('switch'))
    const dialog = screen.getByRole('dialog')
    const [cancel, turnOn] = within(dialog).getAllByRole('button')

    turnOn.focus()
    fireEvent.keyDown(dialog, { key: 'Tab' })
    expect(cancel).toHaveFocus()
    fireEvent.keyDown(dialog, { key: 'Tab', shiftKey: true })
    expect(turnOn).toHaveFocus()
  })

  it('turning it off needs no confirmation', async () => {
    await seed(group({ role: 'ADMIN', summaryEnabled: true }))
    await openGroup()
    await openPanel()
    const toggle = await screen.findByRole('switch', { name: 'AI summaries' })
    expect(toggle).toHaveAttribute('aria-checked', 'true')

    fireEvent.click(toggle)

    expect(screen.queryByRole('dialog')).toBeNull()
    await waitFor(() => expect(toggle).toHaveAttribute('aria-checked', 'false'))
    expect(t.api.settings).toEqual([`${GROUP}=false`])
    await waitFor(() => expect(screen.queryByText('AI summaries on')).toBeNull())
  })

  it('shows the change at once and rolls it back with a message when the server refuses', async () => {
    await seed(group({ role: 'ADMIN' }))
    const answer = deferred<void>()
    t.api.settingAnswers = [answer.promise]
    await openGroup()
    await openPanel()
    const toggle = await screen.findByRole('switch', { name: 'AI summaries' })

    fireEvent.click(toggle)
    fireEvent.click(screen.getByRole('button', { name: 'Turn on' }))
    expect(toggle).toHaveAttribute('aria-checked', 'true')
    expect(toggle).toHaveAttribute('aria-disabled', 'true')
    fireEvent.click(toggle) // unclickable while saving
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(t.api.settings).toHaveLength(1)

    await act(async () => answer.reject(new ApiError(403, 'Only a group admin can do that.')))

    await waitFor(() => expect(toggle).toHaveAttribute('aria-checked', 'false'))
    expect(screen.getByRole('alert')).toHaveTextContent(SWITCH_FAILED)
    expect(toggle).toHaveAttribute('aria-disabled', 'false')
    expect((await t.db.conversations.get(GROUP))?.summaryEnabled).toBeUndefined()
  })
})

describe('Catch-up pill (5.2)', () => {
  it('shows for an opted-in group with more than 30 unread and the flag on', async () => {
    await seed(group({ summaryEnabled: true }), 31, 4)
    await openGroup()

    await waitFor(() => expect(pill(31)).toBeInTheDocument())
  })

  it('not at 30 unread', async () => {
    await seed(group({ summaryEnabled: true }), 30)
    const log = await openGroup()

    expect(await within(log).findByText('m30')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /Summarise/ })).toBeNull()
  })

  it('not when the flag is off for me', async () => {
    await seed(group({ summaryEnabled: true }), 40, 0, [])
    const log = await openGroup()

    expect(await within(log).findByText('m40')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /Summarise/ })).toBeNull()
  })

  it('not when the group has not opted in', async () => {
    await seed(group({ summaryEnabled: false }), 40)
    const log = await openGroup()

    expect(await within(log).findByText('m40')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /Summarise/ })).toBeNull()
  })

  it('my own messages are not unread', async () => {
    await seed(group({ summaryEnabled: true }), 25)
    await t.db.messages.bulkPut(Array.from({ length: 10 }, (_, i) => msg(26 + i, ME)))
    const log = await openGroup()

    expect(await within(log).findByText('m35')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /Summarise/ })).toBeNull()
  })

  it('counts messages a sync brings after the open, and marking them read does not hide the pill', async () => {
    await seed(group({ summaryEnabled: true }), 0, 5)
    const log = await openGroup()
    expect(await within(log).findByText('m5')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /Summarise/ })).toBeNull()

    await act(async () => {
      await t.db.messages.bulkPut(Array.from({ length: 31 }, (_, i) => msg(6 + i)))
      await t.db.cursors.put({ conversationId: GROUP, seq: 36 })
    })
    await waitFor(() => expect(pill(31)).toBeInTheDocument())

    await act(async () => {
      await t.client.store.applyReceipt(GROUP, ME, 36, 'READ')
    })
    await waitFor(async () => expect((await t.db.readState.get(GROUP))?.myLastReadSeq).toBe(36))
    expect(pill(31)).toBeInTheDocument()
    t.api.summaryAnswers = [{ summary: 'ok', messageCount: 31, fromSeq: 6, toSeq: 36 }]
    fireEvent.click(pill(31)!)
    await screen.findByText('ok')
    expect(t.api.summaries).toEqual([`${GROUP}@5`])
  })

  it('asks from the read cursor I had when I opened it, even after the chat marks it read', async () => {
    await seed(group({ summaryEnabled: true }), 35, 7)
    t.api.summaryAnswers = [
      { summary: 'Dinner at eight.', messageCount: 35, fromSeq: 8, toSeq: 42 },
    ]
    await openGroup()
    await waitFor(() => expect(pill(35)).toBeInTheDocument())

    // Marking it read lands while the chat is open; the pill and the summary keep the cursor from the open.
    await act(async () => {
      await t.client.store.applyReceipt(GROUP, ME, 42, 'READ')
    })
    expect(pill(35)).toBeInTheDocument()
    fireEvent.click(pill(35)!)

    expect(await screen.findByText('Dinner at eight.')).toBeInTheDocument()
    expect(t.api.summaries).toEqual([`${GROUP}@7`])
  })
})

describe('SummaryCard (5.2)', () => {
  async function openWithPill(answer: SummaryResult | Error | Promise<SummaryResult>) {
    await seed(group({ summaryEnabled: true }), 31)
    t.api.summaryAnswers = [answer]
    await openGroup()
    await waitFor(() => expect(pill(31)).toBeInTheDocument())
    fireEvent.click(pill(31)!)
    return screen.getByRole('region', { name: 'AI summary' })
  }

  it('says Summarising… with the pill disabled, then the summary and how many messages it read', async () => {
    const answer = deferred<SummaryResult>()
    const card = await openWithPill(answer.promise)

    expect(within(card).getByText('AI')).toBeInTheDocument()
    expect(card).toHaveTextContent('Summarising…')
    expect(pill(31)).toBeDisabled()
    fireEvent.click(pill(31)!)
    expect(t.api.summaries).toHaveLength(1)

    await act(async () =>
      answer.resolve({
        summary: 'Amina plans dinner.\nYoussef agrees.',
        messageCount: 31,
        fromSeq: 1,
        toSeq: 31,
      }),
    )

    const text = await within(card).findByText(/Amina plans dinner\./)
    expect(text).toHaveClass('whitespace-pre-line')
    expect(text.textContent).toBe('Amina plans dinner.\nYoussef agrees.')
    expect(card).toHaveTextContent('Based on 31 messages')
    expect(card).not.toHaveTextContent('Summarising…')
  })

  it('shows markup from the model as text, never as HTML', async () => {
    const card = await openWithPill({
      summary: '<b>x</b> [link](https://evil.example) <img src=x onerror=alert(1)>',
      messageCount: 1,
      fromSeq: 1,
      toSeq: 1,
    })

    expect(
      await within(card).findByText(
        '<b>x</b> [link](https://evil.example) <img src=x onerror=alert(1)>',
      ),
    ).toBeInTheDocument()
    expect(card.querySelector('b, a, img')).toBeNull()
    expect(card).toHaveTextContent('Based on 1 message')
    expect(card).not.toHaveTextContent('1 messages')
  })

  it('nothing to summarise', async () => {
    const card = await openWithPill({ summary: null, messageCount: 0, fromSeq: null, toSeq: null })

    expect(await within(card).findByText('Nothing new to summarise.')).toBeInTheDocument()
    expect(card).not.toHaveTextContent('Based on')
  })

  it.each([
    [
      new ApiError(429, 'Daily summary limit reached, try again tomorrow.', 3_600_000),
      "You've used today's summaries. Try again tomorrow.",
    ],
    [
      new ApiError(503, 'Summary unavailable, try again later.', 30_000),
      'Summary unavailable right now. Try again in a moment.',
    ],
    [new ApiError(500, null), 'Could not summarise. Try again.'],
    [new TypeError('Failed to fetch'), 'Could not summarise. Try again.'],
  ])('an error shows inline in the card (%s)', async (error, text) => {
    const card = await openWithPill(error)

    expect(await within(card).findByRole('alert')).toHaveTextContent(text)
    expect(pill(31)).toBeEnabled()
  })

  it('dismiss hides the card and the pill for this open, and nothing is stored', async () => {
    const card = await openWithPill({
      summary: 'secret summary',
      messageCount: 31,
      fromSeq: 1,
      toSeq: 31,
    })
    await within(card).findByText('secret summary')

    fireEvent.click(within(card).getByRole('button', { name: 'Dismiss summary' }))

    expect(screen.queryByRole('region', { name: 'AI summary' })).toBeNull()
    expect(screen.queryByRole('button', { name: /Summarise/ })).toBeNull()
    for (const table of t.db.tables) {
      expect(JSON.stringify(await table.toArray())).not.toContain('secret summary')
    }
  })
})
