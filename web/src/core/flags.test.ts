import { describe, expect, it, vi } from 'vitest'
import { deferred } from '../test/fakes'
import { AI_SUMMARY, FeatureFlags } from './flags'

describe('FeatureFlags (5.1)', () => {
  it('no flag is on before the first answer', () => {
    expect(new FeatureFlags({ flags: async () => [AI_SUMMARY] }).has(AI_SUMMARY)).toBe(false)
  })

  it('a refresh turns on what the server lists and tells listeners once', async () => {
    const flags = new FeatureFlags({ flags: async () => [AI_SUMMARY] })
    const listener = vi.fn()
    flags.onChange(listener)

    await flags.refresh()
    await flags.refresh()

    expect(flags.has(AI_SUMMARY)).toBe(true)
    expect(flags.has('other')).toBe(false)
    expect(listener).toHaveBeenCalledTimes(1)
  })

  it('a failed refresh means no flags, and never rejects', async () => {
    const answers = [Promise.resolve([AI_SUMMARY]), Promise.reject(new Error('down'))]
    const flags = new FeatureFlags({ flags: () => answers.shift()! })
    await flags.refresh()

    await expect(flags.refresh()).resolves.toBeUndefined()
    expect(flags.has(AI_SUMMARY)).toBe(false)
  })

  it('an unsubscribed listener hears nothing', async () => {
    const flags = new FeatureFlags({ flags: async () => [AI_SUMMARY] })
    const listener = vi.fn()
    flags.onChange(listener)()

    await flags.refresh()

    expect(listener).not.toHaveBeenCalled()
  })

  it('only the latest request counts when two overlap and answer out of order', async () => {
    const older = deferred<string[]>()
    const newer = deferred<string[]>()
    const answers = [older.promise, newer.promise]
    const flags = new FeatureFlags({ flags: () => answers.shift()! })

    const first = flags.refresh()
    const second = flags.refresh()
    newer.resolve([])
    await second
    older.resolve([AI_SUMMARY])
    await first

    expect(flags.has(AI_SUMMARY)).toBe(false)
  })
})
