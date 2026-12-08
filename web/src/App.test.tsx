import { act, fireEvent, render, screen, waitFor } from '@testing-library/react'

import { describe, expect, it, vi } from 'vitest'
import App from './App'
import { ClientProvider } from './ClientProvider'
import type { SocketStatus } from './core/chatSocket'
import type { HdraClient } from './core/hdraClient'

function fakeClient(initial: SocketStatus = 'connecting') {
  let listener: ((s: SocketStatus) => void) | null = null
  const client = {
    status: initial,
    start: vi.fn(),
    stop: vi.fn(),
    onStatus: vi.fn((l: (s: SocketStatus) => void) => {
      listener = l
      return () => {
        listener = null
      }
    }),
  }
  return { client, emit: (s: SocketStatus) => listener?.(s) }
}

function auth(userId: string | null | Error) {
  return {
    init: vi.fn(() => (userId instanceof Error ? Promise.reject(userId) : Promise.resolve(userId))),
    signIn: vi.fn().mockResolvedValue(undefined),
    signOut: vi.fn().mockResolvedValue(undefined),
  }
}

function renderApp(a: ReturnType<typeof auth>, open = vi.fn()) {
  return render(
    <ClientProvider auth={a} open={open}>
      <App />
    </ClientProvider>,
  )
}

describe('App shell', () => {
  it('shows the product name and offers sign-in when signed out', async () => {
    const a = auth(null)
    renderApp(a)
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Hdra')
    expect(screen.getByText('Loading…')).toBeInTheDocument()

    fireEvent.click(await screen.findByRole('button', { name: 'Sign in' }))
    expect(a.signIn).toHaveBeenCalled()
  })

  it('signed in, starts the client and shows its connection status as it changes', async () => {
    const { client, emit } = fakeClient()
    const open = vi.fn().mockResolvedValue(client as unknown as HdraClient)
    renderApp(auth('u1'), open)

    expect(await screen.findByRole('status')).toHaveTextContent('Connecting…')
    expect(open).toHaveBeenCalledWith('u1')
    expect(client.start).toHaveBeenCalled()
    expect(screen.getByText('No conversations yet.')).toBeInTheDocument()

    act(() => emit('online'))
    expect(screen.getByRole('status')).toHaveTextContent('Online')
    act(() => emit('offline'))
    expect(screen.getByRole('status')).toHaveTextContent('Offline')
    act(() => emit('replaced'))
    expect(screen.getByRole('status')).toHaveTextContent('open in another tab')
  })

  it('when the session cannot be renewed, goes back to the sign-in screen', async () => {
    const { client, emit } = fakeClient('online')
    renderApp(auth('u1'), vi.fn().mockResolvedValue(client as unknown as HdraClient))
    await screen.findByRole('status')

    act(() => emit('signedOut'))
    expect(screen.getByRole('alert')).toHaveTextContent('Your session ended')
    expect(screen.getByRole('button', { name: 'Sign in' })).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Sign out' })).not.toBeInTheDocument()
  })

  it('sign-out stops the client before leaving', async () => {
    const { client } = fakeClient('online')
    const a = auth('u1')
    renderApp(a, vi.fn().mockResolvedValue(client as unknown as HdraClient))

    fireEvent.click(await screen.findByRole('button', { name: 'Sign out' }))
    expect(client.stop).toHaveBeenCalled()
    expect(a.signOut).toHaveBeenCalled()
  })

  it('a failed sign-in callback says so and offers sign-in again', async () => {
    renderApp(auth(new Error('state mismatch')))
    expect(await screen.findByRole('alert')).toHaveTextContent('Sign-in did not complete')
    expect(screen.getByRole('button', { name: 'Sign in' })).toBeInTheDocument()
  })

  it('unmounting stops the client', async () => {
    const { client } = fakeClient('online')
    const view = renderApp(auth('u1'), vi.fn().mockResolvedValue(client as unknown as HdraClient))
    await screen.findByRole('status')
    view.unmount()
    expect(client.stop).toHaveBeenCalled()
  })

  it('unmounting while signing in opens nothing', async () => {
    const open = vi.fn()
    const view = renderApp(auth('u1'), open)
    view.unmount()
    await waitFor(() => expect(open).not.toHaveBeenCalled())
  })

  it('useClient outside the provider is a programming error', () => {
    vi.spyOn(console, 'error').mockImplementation(() => undefined)
    expect(() => render(<App />)).toThrow('ClientProvider')
  })
})
