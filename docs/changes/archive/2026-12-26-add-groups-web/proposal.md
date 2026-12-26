# add-groups-web (story 7.1)

## Why
Groups exist only in the API. A creator can never leave their group, and connected users do not see member changes live.

## What changes
Option Balanced (owner, 2026-12-26): web screens for creating and managing groups, an API action to make a member an admin, and a live frame for member changes.

- The frame is a signal, `conversation {conversationId}`, with no member data; the client then re-reads its list over REST, where membership is checked. Older clients drop unknown frame types.
- It goes to the members before and after the change, over the path receipts use: in-process event, `fanout`, Redis node channels. No Kafka: the change is already stored, and a lost frame is repaired by the refresh on the next connect.

## Impact
- Specs: groups
- Code: api `messaging`, `fanout`, `gateway`; web `core`, `chat`; e2e
- Data: none (roles are already stored)
- Risk: each change makes up to 256 clients re-read their list once; the AI summaries switch moves, so its e2e test changes

## Not included
Rename, read-by panel, "X added Y" lines in the chat, taking the admin role away, a live frame for new direct chats or the AI summaries setting.
