import { useClient } from './clientContext'
import type { SocketStatus } from './core/chatSocket'

const STATUS_TEXT: Record<SocketStatus, string> = {
  connecting: 'Connecting…',
  online: 'Online',
  offline: 'Offline. Messages you send will go out when you reconnect.',
  replaced: 'Hdra is open in another tab or window. Use it there, or reload to use it here.',
  signedOut: 'Your session ended. Sign in again.',
}

/** Story 3.2 shell: sign-in and connection status; the conversation list, messages and composer arrive in 3.3. */
export default function App() {
  const { session, signIn, signOut } = useClient()

  return (
    <div className="flex min-h-svh flex-col">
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
      <main className="grid flex-1 place-items-center p-6">
        {session.state === 'loading' && <p className="text-muted">Loading…</p>}
        {session.state === 'signedOut' && (
          <div className="flex flex-col items-center gap-3">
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
        {session.state === 'signedIn' && <p className="text-muted">No conversations yet.</p>}
      </main>
    </div>
  )
}
