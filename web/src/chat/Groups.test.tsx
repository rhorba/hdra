import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { ApiError, type MemberView } from '../core/api'
import { testClient } from '../test/client'
import { conversation, deferred, FakeSocket } from '../test/fakes'
import { ChatHome } from './ChatHome'

const GROUP = 'bbbbbbbbbbbbbbbbbbbbbbbb'
const ME = 'youssef'
const SLOW = { timeout: 5_000 }

let t: ReturnType<typeof testClient>

beforeEach(() => {
  FakeSocket.all = []
  t = testClient(ME)
  t.api.users = [
    { id: 'amina', name: 'Amina' },
    { id: 'karim', name: 'Karim' },
    { id: 'salma', name: 'Salma' },
  ]
})
afterEach(async () => {
  await t.cleanup()
})

const person = (userId: string, role: MemberView['role'] = 'MEMBER'): MemberView => ({
  userId,
  role,
  name: userId[0].toUpperCase() + userId.slice(1),
})

async function openGroup(...members: MemberView[]) {
  t.api.list = [conversation(GROUP, { type: 'GROUP', title: 'Family', members })]
  await t.db.conversations.bulkPut(t.api.list)
  render(<ChatHome client={t.client} status="online" />)
  fireEvent.click(await screen.findByRole('button', { name: /Family/ }, SLOW))
  await screen.findByRole('log', {}, SLOW)
}

async function openPanel(...members: MemberView[]) {
  await openGroup(...members)
  fireEvent.click(titleButton())
  return screen.findByRole('complementary', { name: 'Group info' })
}

const names = (panel: HTMLElement) =>
  within(within(panel).getByRole('list', { name: 'Members' }))
    .getAllByRole('listitem')
    .map((li) => li.querySelector('[data-name]')?.textContent)

/** The title in the chat header; the list row has the same name. */
const titleButton = () =>
  within(screen.getByRole('heading', { level: 2, name: 'Family' })).getByRole('button')

const button = (name: string | RegExp) => screen.getByRole('button', { name })
const confirm = (title: string, action: string) =>
  fireEvent.click(
    within(screen.getByRole('dialog', { name: title })).getByRole('button', { name: action }),
  )

async function pick(dialog: HTMLElement, ...people: string[]) {
  for (const name of people) {
    fireEvent.change(within(dialog).getByRole('searchbox'), { target: { value: name } })
    fireEvent.click(await within(dialog).findByRole('button', { name }))
  }
}

describe('New group (7.1)', () => {
  async function openDialog() {
    render(<ChatHome client={t.client} status="online" />)
    fireEvent.click(await screen.findByRole('button', { name: 'Start a chat' }))
    fireEvent.click(button('New group'))
    return screen.getByRole('dialog', { name: 'New group' })
  }

  it('needs a name and at least one person, then creates the group once and opens it', async () => {
    const dialog = await openDialog()
    const create = within(dialog).getByRole('button', { name: 'Create group' })
    const name = within(dialog).getByLabelText('Group name')
    expect(name).toHaveFocus()
    expect(create).toBeDisabled()

    await pick(dialog, 'Amina', 'Salma', 'Karim')
    expect(create).toBeDisabled()
    fireEvent.change(name, { target: { value: '   ' } })
    expect(create).toBeDisabled()
    fireEvent.change(name, { target: { value: ' Family ' } })
    fireEvent.click(within(dialog).getByRole('button', { name: 'Remove Salma' }))

    const answer = deferred<void>()
    t.api.groupAnswers = [answer.promise]
    fireEvent.click(create)
    fireEvent.click(create)
    await act(async () => answer.resolve())

    const heading = await screen.findByRole('heading', { level: 2, name: 'Family' })
    expect(t.api.groupCalls).toEqual(['create Family: amina,karim'])
    expect(screen.queryByRole('dialog')).toBeNull()
    await waitFor(() => expect(heading).toHaveFocus())
  })

  it('someone already picked shows as picked and can be unpicked in the results', async () => {
    const dialog = await openDialog()
    await pick(dialog, 'Amina')
    const result = within(dialog).getByRole('button', { name: 'Amina' })
    expect(result).toHaveAttribute('aria-pressed', 'true')

    fireEvent.click(result)

    expect(result).toHaveAttribute('aria-pressed', 'false')
    expect(within(dialog).queryByRole('button', { name: 'Remove Amina' })).toBeNull()
  })

  it('shows why the server refused and keeps what was entered', async () => {
    const dialog = await openDialog()
    await pick(dialog, 'Amina')
    fireEvent.change(within(dialog).getByLabelText('Group name'), { target: { value: 'Family' } })
    t.api.groupAnswers = [new ApiError(400, 'Unknown users: amina.'), new Error('offline')]
    const create = within(dialog).getByRole('button', { name: 'Create group' })

    fireEvent.click(create)
    expect(await within(dialog).findByRole('alert')).toHaveTextContent('Unknown users: amina.')
    fireEvent.click(create)
    await waitFor(() =>
      expect(within(dialog).getByRole('alert')).toHaveTextContent('Could not create the group'),
    )

    expect(within(dialog).getByLabelText('Group name')).toHaveValue('Family')
    expect(within(dialog).getByRole('button', { name: 'Remove Amina' })).toBeInTheDocument()
  })

  it('Escape closes it', async () => {
    const dialog = await openDialog()
    fireEvent.keyDown(dialog, { key: 'Escape' })
    expect(screen.queryByRole('dialog')).toBeNull()
  })
})

describe('Group panel (7.1)', () => {
  const trio = [person('amina'), person(ME, 'ADMIN'), person('salma')]

  it('opens from the title with me first, takes focus, and gives it back on Escape', async () => {
    const panel = await openPanel(person('salma'), person('karim', 'ADMIN'), person(ME))

    expect(names(panel)).toEqual(['Youssef (you)', 'Karim', 'Salma'])
    expect(within(panel).getByText('3 members')).toBeInTheDocument()
    expect(within(panel).getAllByText('Admin')).toHaveLength(1)
    expect(within(panel).getByRole('heading', { name: 'Group info' })).toHaveFocus()

    fireEvent.keyDown(panel, { key: 'Escape' })
    expect(screen.queryByRole('complementary')).toBeNull()
    expect(titleButton()).toHaveFocus()
  })

  it('a member who is not an admin can only leave', async () => {
    const panel = await openPanel(person(ME), person('amina', 'ADMIN'), person('salma'))

    expect(
      within(panel)
        .getAllByRole('button')
        .map((b) => b.getAttribute('aria-label') ?? b.textContent),
    ).toEqual(['Close group info', 'Leave group'])
    expect(within(panel).queryByRole('switch')).toBeNull()
  })

  it('a direct chat has no panel', async () => {
    t.api.list = [conversation(GROUP, { peer: 'amina' })]
    await t.db.conversations.bulkPut(t.api.list)
    render(<ChatHome client={t.client} status="online" />)
    fireEvent.click(await screen.findByRole('button', { name: /Amina/ }, SLOW))
    const heading = await screen.findByRole('heading', { level: 2, name: 'Amina' })
    expect(within(heading).queryByRole('button')).toBeNull()
  })

  it('an admin adds people; those already in the group cannot be picked', async () => {
    const panel = await openPanel(...trio)
    fireEvent.click(within(panel).getByRole('button', { name: 'Add people' }))
    const dialog = screen.getByRole('dialog', { name: 'Add people' })
    expect(within(dialog).getByRole('button', { name: 'Add' })).toBeDisabled()

    fireEvent.change(within(dialog).getByRole('searchbox'), { target: { value: 'Amina' } })
    expect(
      await within(dialog).findByRole('button', { name: 'Amina Already in the group' }),
    ).toBeDisabled()
    await pick(dialog, 'Karim')
    fireEvent.click(within(dialog).getByRole('button', { name: 'Add' }))

    await waitFor(() => expect(names(panel)).toContain('Karim'))
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(t.api.groupCalls).toEqual([`members ${GROUP} +karim -`])
  })

  it('removing someone asks first', async () => {
    const panel = await openPanel(...trio)

    fireEvent.click(button('Remove Salma'))
    confirm('Remove Salma?', 'Cancel')
    expect(t.api.groupCalls).toEqual([])

    fireEvent.click(button('Remove Salma'))
    confirm('Remove Salma?', 'Remove')
    await waitFor(() => expect(names(panel)).toEqual(['Youssef (you)', 'Amina']))
    expect(t.api.groupCalls).toEqual([`members ${GROUP} + -salma`])
    expect(within(panel).getByRole('heading', { name: 'Group info' })).toHaveFocus()
  })

  it('making an admin asks first, since it cannot be undone; then I may leave', async () => {
    const panel = await openPanel(...trio)
    expect(within(panel).queryByRole('button', { name: 'Leave group' })).toBeNull()
    expect(panel).toHaveTextContent('Make someone else an admin before you leave.')

    fireEvent.click(button('Make Amina an admin'))
    confirm('Make Amina an admin?', 'Make admin')

    await waitFor(() => expect(within(panel).getAllByText('Admin')).toHaveLength(2))
    expect(t.api.groupCalls).toEqual([`admin ${GROUP} amina`])
    expect(screen.queryByRole('button', { name: 'Make Amina an admin' })).toBeNull()
    expect(button('Leave group')).toBeInTheDocument()
  })

  it('leaving closes the chat without the removal notice', async () => {
    await openPanel(person(ME), person('amina', 'ADMIN'), person('salma'))

    fireEvent.click(button('Leave group'))
    confirm('Leave Family?', 'Leave')

    expect(await screen.findByText('No conversations yet.')).toBeInTheDocument()
    await waitFor(() => expect(screen.queryByRole('complementary')).toBeNull())
    expect(screen.queryByRole('log')).toBeNull()
    expect(screen.queryByText(/no longer in/)).toBeNull()
  })

  it('in a group of two it says why nobody can leave or be removed', async () => {
    const panel = await openPanel(person(ME, 'ADMIN'), person('amina', 'ADMIN'))

    expect(panel).toHaveTextContent('A group needs at least two members')
    expect(screen.queryByRole('button', { name: 'Leave group' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'Remove Amina' })).toBeNull()
    expect(within(panel).getByRole('button', { name: 'Add people' })).toBeInTheDocument()
  })

  it('a refused change says why, and the list shows what the server holds', async () => {
    const panel = await openPanel(...trio)
    t.api.groupAnswers = [new ApiError(403, 'Only a group admin can add or remove other members.')]
    // Meanwhile another admin took my role away from the group's point of view: Karim runs it now.
    t.api.list[0].members = [person(ME), person('karim', 'ADMIN'), person('salma')]

    fireEvent.click(button('Remove Salma'))
    confirm('Remove Salma?', 'Remove')

    expect(await within(panel).findByRole('alert')).toHaveTextContent('Only a group admin can')
    await waitFor(() => expect(names(panel)).toEqual(['Youssef (you)', 'Karim', 'Salma']))
    expect(within(panel).queryByRole('button', { name: 'Remove Salma' })).toBeNull()
  })
})

describe('Live group changes (7.1)', () => {
  async function online() {
    t.client.start()
    await waitFor(() => expect(FakeSocket.all.length).toBeGreaterThan(0))
    const ws = FakeSocket.latest()
    act(() => {
      ws.open()
      ws.receive({ type: 'authenticated', userId: ME })
    })
    await waitFor(() => expect(t.api.listCalls).toBeGreaterThan(0))
    return ws
  }

  it('a group I am added to appears without a message', async () => {
    const ws = await online()
    render(<ChatHome client={t.client} status="online" />)
    expect(await screen.findByText('No conversations yet.')).toBeInTheDocument()

    t.api.list = [conversation(GROUP, { type: 'GROUP', title: 'Family' })]
    act(() => ws.receive({ type: 'conversation', conversationId: GROUP }))

    expect(await screen.findByRole('button', { name: /Family/ })).toBeInTheDocument()
  })

  it('a refused leave keeps the chat open, and a removal after it still gives the notice', async () => {
    const panel = await openPanel(person(ME), person('amina', 'ADMIN'), person('salma'))
    const ws = await online()
    t.api.groupAnswers = [new Error('offline')]
    fireEvent.click(button('Leave group'))
    confirm('Leave Family?', 'Leave')
    expect(await within(panel).findByRole('alert')).toHaveTextContent('Could not leave the group')
    expect(screen.getByRole('log')).toBeInTheDocument()

    t.api.list = []
    act(() => ws.receive({ type: 'conversation', conversationId: GROUP }))

    expect(await screen.findByText('You are no longer in “Family”.')).toBeInTheDocument()
  })

  it('removed while it is open: the chat closes with a notice I can dismiss', async () => {
    await openGroup(person(ME), person('amina', 'ADMIN'), person('salma'))
    const ws = await online()

    t.api.list = []
    act(() => ws.receive({ type: 'conversation', conversationId: GROUP }))

    const notice = await screen.findByText('You are no longer in “Family”.')
    expect(notice.closest('[aria-live=polite]')).not.toBeNull()
    expect(screen.queryByRole('log')).toBeNull()
    expect(screen.queryByRole('textbox', { name: 'Message' })).toBeNull()

    fireEvent.click(button('Dismiss'))
    expect(screen.queryByText(/no longer in/)).toBeNull()
  })
})
