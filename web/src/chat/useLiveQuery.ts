import { liveQuery } from 'dexie'
import { useEffect, useState } from 'react'

export type Live<T> = { state: 'loading' } | { state: 'ready'; value: T } | { state: 'failed' }

/**
 * Story 3.3: the screens read IndexedDB through Dexie live queries, so a message, ack, receipt or sync lands on screen
 * without any wiring. `key` names what the query reads, including which database: a new key re-subscribes. A failed
 * query is reported, not left as a blank screen (3.3 review).
 */
export function useLiveQuery<T>(query: () => Promise<T>, key: string): Live<T> {
  const [result, setResult] = useState<{ key: string; live: Live<T> }>()

  useEffect(() => {
    const subscription = liveQuery(query).subscribe({
      next: (value) => setResult({ key, live: { state: 'ready', value } }),
      error: (error: unknown) => {
        console.error('Hdra: a local query failed', error)
        setResult({ key, live: { state: 'failed' } })
      },
    })
    return () => subscription.unsubscribe()
    // The query is rebuilt every render; `key` is what decides whether it reads something else.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [key])

  return result?.key === key ? result.live : { state: 'loading' }
}
