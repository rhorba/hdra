import { useState } from 'react'
import type { SocketStatus } from '../core/chatSocket'
import type { HdraClient } from '../core/hdraClient'
import { conversationTitle } from '../core/views'
import { ChatView } from './ChatView'
import { ConversationList } from './ConversationList'
import { NewChatDialog } from './NewChatDialog'
import { NewGroupDialog } from './NewGroupDialog'
import { OfflineBanner } from './OfflineBanner'
import { useLiveQuery } from './useLiveQuery'

export interface ChatHomeProps {
  client: HdraClient
  status: SocketStatus
}

/** UX principle: two screens (list, then conversation) on narrow widths; a split view from `md` up. */
export function ChatHome({ client, status }: ChatHomeProps) {
  const [openId, setOpenId] = useState<string | null>(null)
  const [dialog, setDialog] = useState<'chat' | 'group' | null>(null)
  /** A chat opened from the dialog takes focus: the dialog's opener may be hidden on narrow screens. */
  const [focusChat, setFocusChat] = useState(false)
  /** Story 7.1: the title of the group I was removed from while it was open. */
  const [removedFrom, setRemovedFrom] = useState<string | null>(null)
  /** The group I asked to leave: when it goes, that is no news. */
  const [leaving, setLeaving] = useState<string | null>(null)
  const open = useLiveQuery(
    async () => (openId ? client.db.conversations.get(openId) : undefined),
    `${client.db.name}:open:${openId}`,
  )
  // The open conversation as last seen: once its row is gone, its title is too.
  const [seen, setSeen] = useState<{ id: string; title: string } | null>(null)
  if (open.state === 'ready' && open.value) {
    const title = conversationTitle(open.value, client.me)
    if (seen?.id !== open.value.id || seen.title !== title) setSeen({ id: open.value.id, title })
  }
  // The row went away under an open chat: I left the group, or someone removed me.
  if (open.state === 'ready' && !open.value && seen !== null && seen.id === openId) {
    if (leaving !== openId) setRemovedFrom(seen.title)
    setLeaving(null)
    setOpenId(null)
  }

  function started(id: string) {
    setDialog(null)
    setRemovedFrom(null)
    setFocusChat(true)
    setOpenId(id)
  }

  return (
    <div className="flex min-h-0 flex-1 flex-col">
      <OfflineBanner status={status} />
      <div aria-live="polite">
        {removedFrom !== null && (
          <p className="flex items-center justify-between gap-2 bg-accent/15 px-3 py-2 text-sm">
            <span className="min-w-0 break-words">You are no longer in “{removedFrom}”.</span>
            <button
              type="button"
              onClick={() => setRemovedFrom(null)}
              className="shrink-0 rounded px-2 py-1 font-medium"
            >
              Dismiss
            </button>
          </p>
        )}
      </div>
      <div className="flex min-h-0 flex-1">
        <div
          className={`${openId ? 'hidden md:flex' : 'flex'} w-full flex-col md:w-80 md:border-r md:border-black/10`}
        >
          <ConversationList
            client={client}
            selectedId={openId}
            onSelect={(id) => {
              setFocusChat(false)
              setRemovedFrom(null)
              setOpenId(id)
            }}
            onNewChat={() => setDialog('chat')}
          />
        </div>
        <div className={`${openId ? 'flex' : 'hidden md:flex'} min-w-0 flex-1 flex-col`}>
          {openId ? (
            <ChatView
              key={openId}
              client={client}
              conversationId={openId}
              onBack={() => setOpenId(null)}
              focusOnOpen={focusChat}
              onLeaving={(on) => setLeaving(on ? openId : null)}
            />
          ) : (
            <p className="m-auto text-muted">Pick a conversation, or start a chat.</p>
          )}
        </div>
      </div>
      {dialog === 'chat' && (
        <NewChatDialog
          client={client}
          onClose={() => setDialog(null)}
          onStarted={started}
          onNewGroup={() => setDialog('group')}
        />
      )}
      {dialog === 'group' && (
        <NewGroupDialog client={client} onClose={() => setDialog(null)} onCreated={started} />
      )}
    </div>
  )
}
