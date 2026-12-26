# UI: Hdra

Owner: UI Designer · Status: DRAFT

Built so far (story 3.3): ConversationList and MessageList (neither virtualised yet; no "New messages" divider or day separators), Bubble (text only), Composer (no image paste), OfflineBanner, and a Start-a-chat dialog. Story 7.1 added GroupPanel, NewGroupDialog and PeoplePicker, on one shared Dialog (Escape, focus kept inside and given back). Dark mode follows the OS preference.

## Direction
"Medina night market": deep indigo chrome, saffron accent for your own bubbles, soft sand for others'.
The interface is dense and fast, with no decoration inside the message list.

## Tokens (Tailwind theme via CSS variables)
| Token | Light | Dark |
|---|---|---|
| `--bg` | #F6F4EF | #0F1020 |
| `--panel` | #FFFFFF | #171933 |
| `--text` | #1C1B22 | #ECEAF4 |
| `--muted` | #5E5C69 | #A3A1B5 |
| `--bubble-own` | #F4B942 (saffron) | #C98F1E |
| `--on-own` / `--on-own-muted` / `--on-own-danger` | #1C1B22 / #4A4652 / #991B1B | #1C1B22 / #2E2B33 / #4A0B0B |
| `--bubble-other` | #EDE6D8 (sand) | #24264A |
| `--accent` | #3C3F99 (indigo) | #8C90F2 |
| `--read` | #1E3A8A | #172E7A |
| `--danger` (destructive actions, errors on a panel) | #991B1B | #FCA5A5 |
Type: "Inter" 15 px for messages and 13 px for metadata; tabular numbers for times.

## Components
ConversationList (virtualised) · ConversationHeader (presence dot, typing indicator) · MessageList (reverse virtualised,
"New messages" divider, day separators) · Bubble (status ticks, image thumb with blur-up) · Composer (Enter sends,
Shift+Enter adds a newline, paste image) · OfflineBanner · SummaryCard · ReadByPanel.

## Accessibility
Message list has `role="log"` and `aria-live="polite"` for incoming messages; tick states have text alternatives; contrast is AA.
Saffron bubbles carry dark ink in both modes (`--on-own*`): every text pair clears 4.5:1 and the read tick clears 3:1.
Read ticks are bold as well as blue, so they differ from delivered without relying on colour alone (story 3.3 browser check: the old #2F80ED on saffron measured 2.18:1).
