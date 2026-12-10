import { useState } from 'react'
import type { SocketStatus } from '../core/chatSocket'
import type { HdraClient } from '../core/hdraClient'
import { ChatView } from './ChatView'
import { ConversationList } from './ConversationList'
import { NewChatDialog } from './NewChatDialog'
import { OfflineBanner } from './OfflineBanner'

export interface ChatHomeProps {
  client: HdraClient
  status: SocketStatus
}

/** UX principle: two screens (list, then conversation) on narrow widths; a split view from `md` up. */
export function ChatHome({ client, status }: ChatHomeProps) {
  const [openId, setOpenId] = useState<string | null>(null)
  const [newChat, setNewChat] = useState(false)
  /** A chat opened from the dialog takes focus: the dialog's opener may be hidden on narrow screens. */
  const [focusChat, setFocusChat] = useState(false)

  return (
    <div className="flex min-h-0 flex-1 flex-col">
      <OfflineBanner status={status} />
      <div className="flex min-h-0 flex-1">
        <div
          className={`${openId ? 'hidden md:flex' : 'flex'} w-full flex-col md:w-80 md:border-r md:border-black/10`}
        >
          <ConversationList
            client={client}
            selectedId={openId}
            onSelect={(id) => {
              setFocusChat(false)
              setOpenId(id)
            }}
            onNewChat={() => setNewChat(true)}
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
            />
          ) : (
            <p className="m-auto text-muted">Pick a conversation, or start a chat.</p>
          )}
        </div>
      </div>
      {newChat && (
        <NewChatDialog
          client={client}
          onClose={() => setNewChat(false)}
          onStarted={(id) => {
            setNewChat(false)
            setFocusChat(true)
            setOpenId(id)
          }}
        />
      )}
    </div>
  )
}
