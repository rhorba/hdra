# UX: Hdra

Owner: UX Designer · Status: DRAFT

Built so far (story 3.3): journey 1 for direct chats, journeys 2 and 3. Story 5.2 built journey 5: the pill counts others' messages above the read cursor held when the chat opened, so it appears even if sync lands after the open, and the card states loading, quota (429), unavailable (503) and nothing-new; dismiss lasts until the chat is opened again. Story 7.1 built journey 4 without the read-by part: New group in the Start-a-chat dialog, and an info panel opened from the group's title (beside the chat from 1024 px, in its place below). Removing, leaving and making an admin ask first; where the rules forbid leaving, the panel says why instead of offering it; someone removed while the group is open sees it close with a notice. The read-by panel comes later; journey 6 is exercised by the 3.4 Playwright run.

## Journeys
1. **First run:** sign in → "Start a chat" (search users by name) → conversation opens.
2. **Send:** type → Enter. The message appears instantly with a clock icon (pending), then ✓ (acked), ✓✓ (delivered), and blue ✓✓ (read).
3. **Offline:** the banner reads "Offline, messages will send when you're back". Sends queue with the clock icon. On reconnect they flush in order and history syncs silently.
4. **Group:** create → name + members → the info panel shows "Read by 5 of 8" per message on long-press or hover.
5. **Catch-up:** a group with more than 30 unread messages shows a pill: "✨ Summarise 47 unread". The summary appears in a dismissible card, labelled AI.
6. **Second device:** opening the web app in another browser shows the same history and read state within a second.

## Principles
- Never show a spinner where the optimistic message can be shown instead.
- A failed send (after retries) shows "Not sent, tap to retry" inline, not a toast.
- Unread counts and the divider ("New messages") come from cursors and are identical on every device.
- Mobile-first layout: list → conversation as two screens on narrow widths, split view on wide screens.
