import { createContext, useContext } from 'react'
import type { SocketStatus } from './core/chatSocket'
import type { HdraClient } from './core/hdraClient'

export type Session =
  | { state: 'loading' }
  | { state: 'signedOut'; error?: string }
  | { state: 'signedIn'; userId: string; client: HdraClient; status: SocketStatus }

export interface ClientContextValue {
  session: Session
  signIn(): void
  signOut(): void
}

export const ClientContext = createContext<ClientContextValue | null>(null)

/** The signed-in client and its connection status (story 3.2); the chat screens use it from story 3.3. */
export function useClient(): ClientContextValue {
  const value = useContext(ClientContext)
  if (!value) throw new Error('useClient needs a ClientProvider')
  return value
}
