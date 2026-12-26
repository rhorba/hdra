import { describe, expect, it } from 'vitest'
import { parseServerFrame } from './protocol'

describe('parseServerFrame', () => {
  it('reads every known server frame', () => {
    for (const type of [
      'authenticated',
      'pong',
      'ack',
      'error',
      'msg',
      'receipt',
      'typing',
      'conversation',
    ]) {
      expect(parseServerFrame(JSON.stringify({ type }))?.type).toBe(type)
    }
  })

  it.each([
    ['not JSON', '{'],
    ['an array', '[1]'],
    ['null', 'null'],
    ['no type', '{"seq":1}'],
    ['an unknown type', '{"type":"reauth"}'],
    ['a non-string type', '{"type":7}'],
  ])('drops %s', (_, data) => {
    expect(parseServerFrame(data)).toBeNull()
  })

  it('drops binary data', () => {
    expect(parseServerFrame(new ArrayBuffer(2))).toBeNull()
  })
})
