# UI: Hdra

Owner: UI Designer · Status: DRAFT

Built so far (story 3.3): ConversationList and MessageList (neither virtualised yet; no "New messages" divider or day separators), Bubble (text only), Composer (no image paste), OfflineBanner, and a Start-a-chat dialog. Dark mode follows the OS preference.

## Direction
"Medina night market": deep indigo chrome, saffron accent for your own bubbles, soft sand for others'.
The interface is dense and fast, with no decoration inside the message list.

## Tokens (Tailwind theme via CSS variables)
| Token | Light | Dark |
|---|---|---|
| `--bg` | #F6F4EF | #0F1020 |
| `--panel` | #FFFFFF | #171933 |
| `--text` | #1C1B22 | #ECEAF4 |
| `--muted` | #6A6875 | #A3A1B5 |
| `--bubble-own` | #F4B942 (saffron) | #C98F1E |
| `--bubble-other` | #EDE6D8 (sand) | #24264A |
| `--accent` | #3C3F99 (indigo) | #8C90F2 |
| `--read` | #2F80ED | #6AA8FF |
Type: "Inter" 15 px for messages and 13 px for metadata; tabular numbers for times.

## Components
ConversationList (virtualised) · ConversationHeader (presence dot, typing indicator) · MessageList (reverse virtualised,
"New messages" divider, day separators) · Bubble (status ticks, image thumb with blur-up) · Composer (Enter sends,
Shift+Enter adds a newline, paste image) · OfflineBanner · SummaryCard · ReadByPanel.

## Accessibility
Message list has `role="log"` and `aria-live="polite"` for incoming messages; tick states have text alternatives; contrast is AA.
