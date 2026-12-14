import { ChatHome } from './chat/ChatHome'
import { useClient } from './clientContext'
import type { SocketStatus } from './core/chatSocket'

const STATUS_TEXT: Record<SocketStatus, string> = {
  connecting: 'Connecting…',
  online: 'Online',
  offline: 'Offline',
  replaced: 'Open in another tab',
  tooManyConnections: 'Too many devices',
  signedOut: 'Signed out',
}

/** Sign-in and connection status (3.2); signed in, the chat screens (3.3). */
export default function App() {
  const { session, signIn, signOut } = useClient()

  return (
    <div className="flex h-svh flex-col">
      <header className="flex items-center gap-3 bg-accent px-4 py-3 text-white">
        <h1 className="text-lg font-semibold">
          Hdra <span lang="ar">· هضرة</span>
        </h1>
        {session.state === 'signedIn' && (
          <>
            <p role="status" className="ml-auto text-sm">
              {STATUS_TEXT[session.status]}
            </p>
            <button type="button" onClick={signOut} className="rounded px-2 py-1 text-sm underline">
              Sign out
            </button>
          </>
        )}
      </header>
      <main className="flex min-h-0 flex-1 flex-col">
        {session.state === 'loading' && <p className="m-auto text-muted">Loading…</p>}
        {session.state === 'signedOut' && (
          <div className="m-auto flex flex-col items-center gap-3">
            {session.error && <p role="alert">{session.error}</p>}
            <button
              type="button"
              onClick={signIn}
              className="rounded bg-accent px-4 py-2 font-medium text-white"
            >
              Sign in
            </button>
          </div>
        )}
        {session.state === 'signedIn' && (
          <ChatHome client={session.client} status={session.status} />
        )}
      </main>
    </div>
  )
}
