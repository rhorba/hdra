import { afterEach, describe, expect, it } from 'vitest'
import { HdraDb, deviceId } from './db'

const dbs: HdraDb[] = []
function open(user: string) {
  const db = new HdraDb(user)
  dbs.push(db)
  return db
}

afterEach(async () => {
  for (const db of dbs.splice(0)) await db.delete()
})

describe('deviceId', () => {
  it('is created once and kept for the same user', async () => {
    let n = 0
    const db = open('amina')
    const first = await deviceId(db, () => `dev-${++n}`)
    const again = await deviceId(open('amina'), () => `dev-${++n}`)
    expect(first).toBe('dev-1')
    expect(again).toBe('dev-1')
  })

  it('differs per user, since each user has their own database', async () => {
    await deviceId(open('amina'), () => 'a')
    expect(await deviceId(open('youssef'), () => 'y')).toBe('y')
  })

  it('defaults to a random UUID, which the auth frame pattern accepts', async () => {
    expect(await deviceId(open('salma'))).toMatch(/^[A-Za-z0-9_-]{1,64}$/)
  })
})
