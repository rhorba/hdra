import { describe, expect, it } from 'vitest'
import type { OutboxEntry, ReadStateRow, StoredMessage } from './db'
import {
  TICK_LABEL,
  chatItems,
  conversationTitle,
  nameOf,
  previewOf,
  tickOf,
  isUnread,
} from './views'
import { conversation } from '../test/fakes'

const ME = 'youssef'
const group = conversation('g', {
  type: 'GROUP',
  title: 'Family',
  members: [
    { userId: ME, role: 'ADMIN', name: 'Youssef' },
    { userId: 'amina', role: 'MEMBER', name: 'Amina' },
    { userId: 'salma', role: 'MEMBER', name: 'Salma' },
  ],
})

function state(
  members: Array<[string, number | null, number | null]>,
  mine: number | null = null,
): ReadStateRow {
  return {
    conversationId: 'g',
    myLastReadSeq: mine,
    members: members.map(([userId, lastDeliveredSeq, lastReadSeq]) => ({
      userId,
      lastDeliveredSeq,
      lastReadSeq,
    })),
  }
}

function msg(
  seq: number,
  senderId: string,
  body: string | null = `m${seq}`,
  unreadable = false,
): StoredMessage {
  return { conversationId: 'g', seq, senderId, clientMsgId: null, body, unreadable, ts: seq }
}

describe('tickOf', () => {
  it('sent until every other member has it, then delivered, then read', () => {
    expect(tickOf(3, group, undefined, ME)).toBe('sent')
    expect(tickOf(3, group, state([['amina', 3, 3]]), ME)).toBe('sent')
    expect(
      tickOf(
        3,
        group,
        state([
          ['amina', 3, null],
          ['salma', 3, null],
        ]),
        ME,
      ),
    ).toBe('delivered')
    expect(
      tickOf(
        3,
        group,
        state([
          ['amina', 9, 3],
          ['salma', 3, 2],
        ]),
        ME,
      ),
    ).toBe('delivered')
    expect(
      tickOf(
        3,
        group,
        state([
          ['amina', 3, 3],
          ['salma', 4, 4],
        ]),
        ME,
      ),
    ).toBe('read')
    expect(
      tickOf(
        4,
        group,
        state([
          ['amina', 3, 3],
          ['salma', 4, 4],
        ]),
        ME,
      ),
    ).toBe('sent')
  })

  it('a member the read state knows but the conversation table does not yet must also have read it', () => {
    // Added by someone else: the table is stale until the next refresh, the synced read state is not.
    const s = state([
      ['amina', 3, 3],
      ['salma', 3, 3],
      ['karim', 3, null],
    ])
    expect(tickOf(3, group, s, ME)).toBe('delivered')
  })

  it('my own cursors do not count, and with nobody else it stays sent', () => {
    const alone = conversation('a', { members: [{ userId: ME, role: 'ADMIN', name: 'Y' }] })
    expect(tickOf(1, alone, state([[ME, 5, 5]]), ME)).toBe('sent')
    // No conversation row yet: the read state alone names the others.
    expect(tickOf(1, undefined, state([['amina', 5, 5]]), ME)).toBe('read')
    expect(tickOf(1, undefined, undefined, ME)).toBe('sent')
  })

  it('every tick has a text alternative', () => {
    expect(Object.keys(TICK_LABEL).sort()).toEqual([
      'delivered',
      'failed',
      'pending',
      'read',
      'sent',
    ])
  })
})

describe('isUnread', () => {
  it('is a message from someone else above my read cursor', () => {
    expect(isUnread(msg(3, 'amina'), 2, ME)).toBe(true)
    expect(isUnread(msg(3, 'amina'), 3, ME)).toBe(false)
    expect(isUnread(msg(3, ME), null, ME)).toBe(false)
    expect(isUnread(msg(1, 'salma'), undefined, ME)).toBe(true)
  })

  it('never a DELETE event or a tombstone (4.4)', () => {
    expect(isUnread({ ...msg(3, 'amina', null), type: 'DELETE', targetSeq: 1 }, 2, ME)).toBe(false)
    expect(isUnread({ ...msg(3, 'amina', null), deleted: true }, 2, ME)).toBe(false)
  })
})

describe('titles, names and previews', () => {
  it('a direct conversation is named after the other member, a group after its title', () => {
    expect(conversationTitle(conversation('d', { peer: 'amina' }), ME)).toBe('Amina')
    expect(conversationTitle(group, ME)).toBe('Family')
    expect(conversationTitle({ ...group, title: null }, ME)).toBe('Group')
    expect(
      conversationTitle(
        conversation('a', { members: [{ userId: ME, role: 'ADMIN', name: 'Y' }] }),
        ME,
      ),
    ).toBe('Just you')
  })

  it('a sender name comes from the members, else the id', () => {
    expect(nameOf(group, 'salma')).toBe('Salma')
    expect(nameOf(group, 'left-long-ago')).toBe('left-long-ago')
    expect(nameOf(undefined, 'amina')).toBe('amina')
  })

  it('the preview is the newest message, mine prefixed, an unreadable one labelled', () => {
    expect(previewOf(undefined, ME)).toBe('')
    expect(previewOf(msg(1, 'amina', 'salam'), ME)).toBe('salam')
    expect(previewOf(msg(1, ME, 'salam'), ME)).toBe('You: salam')
    expect(previewOf(msg(1, 'amina', null, true), ME)).toBe('Message unavailable')
    expect(previewOf(msg(1, 'amina', null), ME)).toBe('')
    expect(
      previewOf(
        {
          ...msg(1, ME, null),
          media: { id: 'm1', mime: 'image/jpeg', size: 1234, w: 800, h: 600 },
        },
        ME,
      ),
    ).toBe('You: Photo')
  })

  it('a deleted newest message says so, mine or not, never its body or photo (4.4)', () => {
    expect(previewOf({ ...msg(1, 'amina', null), deleted: true }, ME)).toBe(
      'This message was deleted',
    )
    expect(previewOf({ ...msg(1, ME, null), deleted: true, type: 'IMAGE' }, ME)).toBe(
      'This message was deleted',
    )
  })
})

describe('chatItems', () => {
  it('DELETE events never become a row; tombstones do (4.4)', () => {
    const items = chatItems(
      [
        { ...msg(1, ME, null), deleted: true },
        msg(2, 'amina'),
        { ...msg(3, ME, null), type: 'DELETE', targetSeq: 1 },
      ],
      [],
      ME,
    )
    expect(items.map((i) => i.key)).toEqual(['s1', 's2'])
  })

  it('stored messages by seq, then queued sends by when they were written', () => {
    const queued: OutboxEntry[] = [
      { clientMsgId: 'q2', conversationId: 'g', body: 'b', createdAt: 20, state: 'failed' },
      { clientMsgId: 'q1', conversationId: 'g', body: 'a', createdAt: 10, state: 'pending' },
    ]
    const items = chatItems([msg(2, 'amina'), msg(1, ME)], queued, ME)

    expect(items.map((i) => i.key)).toEqual(['s1', 's2', 'qq1', 'qq2'])
    expect(items[0]).toMatchObject({ kind: 'stored', mine: true })
    expect(items[1]).toMatchObject({ kind: 'stored', mine: false })
  })

  it('photos still uploading sit among the queued sends by time; one already queued or stored shows once (4.1)', () => {
    const queued: OutboxEntry[] = [
      { clientMsgId: 'a', conversationId: 'g', body: 'a', createdAt: 10, state: 'pending' },
      { clientMsgId: 'up1', conversationId: 'g', body: '', createdAt: 30, state: 'pending' },
    ]
    const upload = (id: string, createdAt: number) => ({
      id,
      conversationId: 'g',
      preview: 'blob:x',
      w: 1,
      h: 1,
      progress: 0,
      state: 'uploading' as const,
      createdAt,
    })
    const stored = { ...msg(1, ME), clientMsgId: 'up0' }
    const items = chatItems([stored], queued, ME, [
      upload('up0', 1),
      upload('up1', 5),
      upload('up2', 20),
    ])

    expect(items.map((i) => [i.kind, i.key])).toEqual([
      ['stored', 'qup0'],
      ['queued', 'qa'],
      ['upload', 'qup2'],
      ['queued', 'qup1'],
    ])
  })
})
