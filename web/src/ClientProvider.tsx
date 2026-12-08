import { useEffect, useMemo, useState, type ReactNode } from 'react'
import { ClientContext, type Session } from './clientContext'
import type { Auth } from './core/auth'
import type { HdraClient } from './core/hdraClient'

export interface ClientProviderProps {
  auth: Pick<Auth, 'init' | 'signIn' | 'signOut'>
  /** Builds the client for the signed-in user (HdraClient.open in the app, a fake in tests). */
  open: (userId: string) => Promise<HdraClient>
  children: ReactNode
}

/**
 * Story 3.2: finishes sign-in, then runs one HdraClient for the signed-in user while mounted. Tokens stay inside
 * Auth (in memory); nothing here stores them.
 */
export function ClientProvider({ auth, open, children }: ClientProviderProps) {
  const [session, setSession] = useState<Session>({ state: 'loading' })

  useEffect(() => {
    let cancelled = false
    let client: HdraClient | null = null
    let offStatus: (() => void) | null = null

    async function boot() {
      try {
        const userId = await auth.init()
        if (cancelled) return
        if (!userId) {
          setSession({ state: 'signedOut' })
          return
        }
        const opened = await open(userId)
        if (cancelled) return
        client = opened
        offStatus = opened.onStatus((status) =>
          // The token could not be renewed: back to the sign-in screen, which can sign in again directly.
          setSession(
            status === 'signedOut'
              ? { state: 'signedOut', error: 'Your session ended. Sign in again.' }
              : { state: 'signedIn', userId, client: opened, status },
          ),
        )
        setSession({ state: 'signedIn', userId, client: opened, status: opened.status })
        opened.start()
      } catch {
        if (!cancelled)
          setSession({ state: 'signedOut', error: 'Sign-in did not complete. Try again.' })
      }
    }

    void boot()
    return () => {
      cancelled = true
      offStatus?.()
      client?.stop()
    }
  }, [auth, open])

  const value = useMemo(
    () => ({
      session,
      signIn: () => void auth.signIn(),
      signOut: () => {
        if (session.state === 'signedIn') session.client.stop()
        void auth.signOut()
      },
    }),
    [auth, session],
  )

  return <ClientContext.Provider value={value}>{children}</ClientContext.Provider>
}
