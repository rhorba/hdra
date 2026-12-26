import { useEffect, useState } from 'react'
import type { UserSummary } from '../core/api'
import type { HdraClient } from '../core/hdraClient'

/** Story 3.0: the directory answers from two characters. */
export const MIN_QUERY = 2
export const SEARCH_DELAY_MS = 250

/** The answer for one query; while the query typed has no answer yet, the search is running. */
type Answer = { query: string; users: UserSummary[] } | { query: string; failed: true }

export interface PeopleSearch {
  /** Who was found; null while there is nothing to list. */
  users: UserSummary[] | null
  /** What to say instead of, or about, the results; empty when they speak for themselves. */
  hint: string
}

/** Searches the directory as the user types, one request per pause. */
export function usePeopleSearch(
  client: HdraClient,
  q: string,
  delayMs = SEARCH_DELAY_MS,
): PeopleSearch {
  const [answer, setAnswer] = useState<Answer | null>(null)
  const query = q.trim()
  const tooShort = [...query].length < MIN_QUERY

  useEffect(() => {
    if (tooShort) return
    const abort = new AbortController()
    const timer = setTimeout(() => {
      client.api
        .searchUsers(query, abort.signal)
        .then((found) => setAnswer({ query, users: found }))
        .catch(() => {
          if (!abort.signal.aborted) setAnswer({ query, failed: true })
        })
    }, delayMs)
    return () => {
      clearTimeout(timer)
      abort.abort()
    }
  }, [client, query, tooShort, delayMs])

  if (tooShort) return { users: null, hint: `Type at least ${MIN_QUERY} letters.` }
  if (answer?.query !== query) return { users: null, hint: 'Searching…' }
  if (!('users' in answer)) return { users: null, hint: 'Search is unavailable right now.' }
  if (answer.users.length === 0) return { users: null, hint: 'Nobody found.' }
  return { users: answer.users, hint: '' }
}
