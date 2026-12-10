import { liveQuery } from 'dexie'
import { useEffect, useState } from 'react'

/**
 * Story 3.3: the screens read IndexedDB through Dexie live queries, so a message, ack, receipt or sync lands on screen
 * without any wiring. `undefined` until the first result; `key` names what the query reads (a new key re-subscribes).
 */
export function useLiveQuery<T>(query: () => Promise<T>, key: string): T | undefined {
  const [result, setResult] = useState<{ key: string; value: T }>()

  useEffect(() => {
    const subscription = liveQuery(query).subscribe({
      next: (value) => setResult({ key, value }),
      error: () => undefined,
    })
    return () => subscription.unsubscribe()
    // The query is rebuilt every render; `key` is what decides whether it reads something else.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [key])

  return result?.key === key ? result.value : undefined
}
