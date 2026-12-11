# Database Design: Hdra

Owner: DBA · Status: DRAFT

## 1. Selection
MongoDB 7 runs as a replica set (one node locally and in the demo, three in the designed prod setup). Redis is ephemeral-only: losing it loses presence, never messages.

## 2. Collections, indexes and validation
The collections are listed in `system-design-hdra.md`, Step 2. Every collection gets a `$jsonSchema` validator (created by a migration, ADR-7):
- `users` (story 3.0, M007): `_id` (the Keycloak subject), `name` 1–100, `nameLower` (≤ 300: lower-casing can lengthen), `createdAt`, `updatedAt` required; `email` ≤ 320 optional.
- `messages`: `conversationId`, `seq` (long ≥ 1), `senderId`, `clientMsgId`, `type` enum, `createdAt` required.
  IMAGE messages (story 4.1, M008) store a sealed empty body and a `media` object: `key` (`media/{conversationId}/{mediaId}`, never sent to clients), `mime` (jpeg|png|webp) and `size` (≥ 1) from the store's HEAD, `w`/`h` (int ≥ 1), `status`, all required; `thumbKey` (string) optional, absent until a thumbnail exists.
  `status` lifecycle: `PENDING` on insert → `READY` (thumbnail at `{key}-thumb`, `w`/`h` replaced by the displayed size: the image header's, swapped for EXIF orientations 5–8) or `FAILED` (object missing, larger than 5 MB, malformed media id, not a readable JPEG/PNG/WebP, over its format's pixel cap, or a decoder Error). One conditional `$set` filtered on `media.status: PENDING`, by `{conversationId, seq}`, so READY and FAILED are final and a replayed event is a no-op. A thumbnail that hits only transient store errors stays PENDING; clients then show the full image.
- `conversations`: `type` enum; `members` array of 2–256 items; DIRECT conversations have exactly 2 members.
  Member changes are a compare-and-set on `membersVersion` (absent = 0) with a pipeline update, so fields other modules keep on a member (receipt cursors) survive.
  Conversations only gain user ids present in `users` (story 3.0); the check is in the service, not the validator.
  Each member carries `joinedSeq` (long ≥ 0, required by the validator after the M005 backfill): the conversation's `lastSeq` when the member was added, read from `$lastSeq` inside the same pipeline update, so no send can slip between the read and the add. Creation sets 0. A member removed and added again gets a fresh `joinedSeq` (story 1.5).

| Index | Purpose |
|---|---|
| `messages {conversationId:1, seq:-1}` UNIQUE | History pages, sync range reads, no two messages with one seq |
| `messages {conversationId:1, senderId:1, clientMsgId:1}` UNIQUE | Dedupe of retries |
| `messages {deletedAt:1}` partial (exists) | Cleanup job |
| `conversations {"members.userId":1, updatedAt:-1}` | Conversation list, sync |
| `conversations {directKey:1}` UNIQUE sparse | One DIRECT conversation per pair (`directKey` = sorted userIds) |
| `devices {userId:1}` | Fan-out lookup fallback |
| `users {nameLower:1, _id:1}` | Directory name prefix search: an anchored, quoted regex becomes an index range (story 3.0, M007) |

## 3. Rules that must not be undone
1. **Seq comes only from `$inc` on `conversations.lastSeq`**, never from the client and never from `count()`.
2. **Ack only after the insert is acknowledged** (`WriteConcern.MAJORITY` in prod).
3. **Receipts use `$max`**, so a late DELIVERED never lowers a READ cursor and cursors never go backwards.
   One `updateOne` per receipt (story 2.2): the filter holds the membership (`members.userId`) **and** `lastSeq >= upToSeq`, so a client cannot
   mark messages read before they exist; READ raises `lastReadSeq` and `lastDeliveredSeq` together (read implies delivered). `updatedAt` is not
   touched (a read must not reorder the conversation list). Only a receipt that moved a cursor is fanned out.
4. **Bodies are stored encrypted** (`bodyEnc`, `keyVersion`); plaintext is never written, including in logs.
   Interim (story 1.4): AES-256-GCM under `HDRA_MASTER_KEY` directly, `keyVersion: 1`, conversation id as AAD, layout IV(12) ‖ ciphertext ‖ tag. Story 4.2 introduces per-conversation data keys as `keyVersion ≥ 2`; version-1 bodies stay readable.
5. Gaps in seq are legal. Code must never assume `seq` is contiguous.
6. **History and sync return only `seq > joinedSeq`** of the caller's member entry, so a member never reads what was sent before they joined (story 1.5). Sync (3.1) reads the caller's conversations through `members.userId_updatedAt`, projecting only `lastSeq` and each member's `joinedSeq` and cursors, then reads messages forward on `{conversationId, seq}`.

## 4. Integrity tests (Testcontainers)
Duplicate seq rejected · duplicate clientMsgId rejected · a third DIRECT member rejected by the validator · `$max` cursor never decreases · a member added at `lastSeq` N has `joinedSeq` N · the backfill gives pre-1.5 members `joinedSeq` 0.

## 5. Redis keys
`route:{userId}` hash deviceId → nodeId, **per-field** TTL 60 s (`HEXPIRE`, Redis ≥ 7.4) set on auth and refreshed on every ping;
removed on close only if the field still names this node (Lua compare-and-delete), so a reconnect on another node survives the old close ·
presence (story 2.3) has no key of its own: a user is online while `route:{userId}` holds a device ·
`lastseen:{userId}` epoch ms, set in the same script as every route assign (auth, ping) and on close, TTL 30 days ·
`rl:{userId}:{bucket}` · channel `hdra:node:{nodeId}` (typing travels it too: no `hdra:typing` channel)
(pub/sub ignores the DB index, so channels are prefixed: Redis is shared with Nuzul). Payloads on `hdra:node:*` carry ciphertext only (story 2.1).
