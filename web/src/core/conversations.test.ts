import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { ConversationsRepo, REFRESH_BACKOFF_MS } from './conversations'
import { HdraDb } from './db'
import { MAX_CONVERSATIONS } from './api'
import { FakeApi, conversation, deferred } from '../test/fakes'

let db: HdraDb
let api: FakeApi
let n = 0

beforeEach(() => {
  db = new HdraDb(`conversations-${++n}`)
  api = new FakeApi()
})
afterEach(async () => {
  await db.delete()
})

const ids = async () => (await db.conversations.toArray()).map((c) => c.id).sort()

describe('Group changes (7.1)', () => {
  const group = (id: string) => conversation(id, { type: 'GROUP', title: 'Family' })

  it('stores a new group and the answer to each change', async () => {
    const repo = new ConversationsRepo(db, api)

    const { id } = await repo.createGroup('Family', ['amina'])
    expect((await db.conversations.get(id))?.title).toBe('Family')

    await repo.changeMembers(id, { add: ['karim'] })
    await repo.makeAdmin(id, 'karim')
    expect((await db.conversations.get(id))?.members.map((m) => `${m.userId} ${m.role}`)).toEqual([
      'youssef ADMIN',
      'amina MEMBER',
      'karim ADMIN',
    ])
  })

  it('leaving drops the group', async () => {
    const repo = new ConversationsRepo(db, api)
    api.list = [group('a')]
    await repo.refresh()

    await repo.leave('a', 'youssef')

    expect(await ids()).toEqual([])
  })

  it('a refused leave keeps the group', async () => {
    const repo = new ConversationsRepo(db, api)
    api.list = [group('a')]
    await repo.refresh()
    api.groupAnswers = [new Error('409')]

    await expect(repo.leave('a', 'youssef')).rejects.toThrow('409')

    expect(await ids()).toEqual(['a'])
  })

  it('a change made while a refresh is in flight has the last word', async () => {
    const repo = new ConversationsRepo(db, api)
    api.list = [group('a')]
    await repo.refresh()
    const gate = deferred<void>()
    const real = api.conversations.bind(api)
    let first = true
    api.conversations = async () => {
      const answer = await real()
      if (first) {
        first = false
        await gate.promise
      }
      return answer
    }

    const refreshing = repo.refresh() // answered before the change, arriving after it
    await repo.leave('a', 'youssef')
    gate.resolve()
    await refreshing

    expect(await ids()).toEqual([])
  })

  it('a changed group missing from a full page is one I am no longer in', async () => {
    const repo = new ConversationsRepo(db, api)
    await db.conversations.bulkPut([group('removed'), group('old')])
    api.list = Array.from({ length: MAX_CONVERSATIONS }, (_, i) => conversation(`c${i}`))

    await repo.changed('removed')

    expect(await db.conversations.get('removed')).toBeUndefined()
    expect(await db.conversations.get('old')).toBeDefined()
  })
})

describe('ConversationsRepo', () => {
  it('a refresh stores what the server lists and drops what it no longer lists', async () => {
    const repo = new ConversationsRepo(db, api)
    api.list = [conversation('a'), conversation('b')]
    await repo.refresh()
    expect(await ids()).toEqual(['a', 'b'])

    api.list = [conversation('b', { lastSeq: 3 })]
    await repo.refresh()
    expect(await ids()).toEqual(['b'])
    expect((await db.conversations.get('b'))?.lastSeq).toBe(3)
  })

  it('a full page keeps rows the page did not reach', async () => {
    const repo = new ConversationsRepo(db, api)
    await db.conversations.put(conversation('old'))
    api.list = Array.from({ length: MAX_CONVERSATIONS }, (_, i) => conversation(`c${i}`))

    await repo.refresh()

    expect(await db.conversations.get('old')).toBeDefined()
  })

  it('asks made during a refresh share one follow-up', async () => {
    const repo = new ConversationsRepo(db, api)
    const gate = deferred<void>()
    const real = api.conversations.bind(api)
    api.conversations = async () => {
      await gate.promise
      return real()
    }

    const first = repo.refresh()
    const second = repo.refresh()
    const third = repo.refresh()
    gate.resolve()
    await Promise.all([first, second, third])

    expect(api.listCalls).toBe(2)
  })

  it('ensure refreshes only for a conversation it lacks, and asks once about one the server does not list', async () => {
    const repo = new ConversationsRepo(db, api)
    api.list = [conversation('a')]

    await repo.ensure('a')
    await repo.ensure('a')
    expect(api.listCalls).toBe(1)

    await repo.ensure('gone')
    await repo.ensure('gone')
    expect(api.listCalls).toBe(2)
  })

  it('a conversation started while a refresh is in flight survives that refresh (3.3 review)', async () => {
    const repo = new ConversationsRepo(db, api)
    const gate = deferred<void>()
    const listed = [conversation('a')]
    api.conversations = async () => {
      const answer = listed.map((c) => structuredClone(c)) // the list as the server read it
      await gate.promise
      api.listCalls++
      return answer
    }

    const refreshing = repo.refresh()
    const started = await repo.startDirect('salma')
    gate.resolve()
    await refreshing

    expect(await db.conversations.get(started.id)).toBeDefined()
  })

  it('after a failed refresh, ensure waits before asking again', async () => {
    let now = 1_000
    const repo = new ConversationsRepo(db, api, () => now)
    api.failNext = new Error('down')
    await repo.ensure('x').catch(() => undefined)
    expect(api.listCalls).toBe(1)

    await repo.ensure('y')
    expect(api.listCalls).toBe(1)

    now += REFRESH_BACKOFF_MS
    await repo.ensure('y')
    expect(api.listCalls).toBe(2)
  })

  it('startDirect stores the conversation it returns', async () => {
    const repo = new ConversationsRepo(db, api)

    const started = await repo.startDirect('salma')

    expect(api.started).toEqual(['salma'])
    expect(await db.conversations.get(started.id)).toEqual(started)
  })

  it('a failed refresh rejects and the next one runs', async () => {
    const repo = new ConversationsRepo(db, api)
    api.failNext = new Error('down')
    await expect(repo.refresh()).rejects.toThrow('down')

    api.list = [conversation('a')]
    await repo.refresh()
    expect(await ids()).toEqual(['a'])
  })

  it('a group setting written during a refresh is not overwritten by its older answer (5.2)', async () => {
    const repo = new ConversationsRepo(db, api)
    const group = conversation('g', { type: 'GROUP', title: 'Family' })
    api.list = [group]
    await repo.refresh()
    const gate = deferred<void>()
    const real = api.conversations.bind(api)
    let calls = 0
    api.conversations = async () => {
      // The first answer is read before the change and held back until after it.
      const answer = await real()
      if (++calls === 1) await gate.promise
      return answer
    }

    const stale = repo.refresh()
    await new Promise((resolve) => setTimeout(resolve, 0))
    await repo.setSummaryEnabled('g', true)
    gate.resolve()
    await stale

    await expect.poll(async () => (await db.conversations.get('g'))?.summaryEnabled).toBe(true)
    expect(calls).toBe(2)
  })
})
