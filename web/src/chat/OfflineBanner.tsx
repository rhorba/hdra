import type { SocketStatus } from '../core/chatSocket'

const TEXT: Partial<Record<SocketStatus, string>> = {
  offline: "Offline, messages will send when you're back",
  replaced: 'Hdra is open in another tab or window. Use it there, or reload to use it here.',
  tooManyConnections:
    "You're connected on too many devices. Close one and we'll reconnect automatically.",
}

/** UX journey 3. Visual only: the header's status line already announces the change. */
export function OfflineBanner({ status }: { status: SocketStatus }) {
  const text = TEXT[status]
  if (!text) return null
  return <p className="bg-amber-100 px-4 py-2 text-center text-sm text-amber-950">{text}</p>
}
