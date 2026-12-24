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
  Story 4.4 (M010, a full copy of M008's schema): `type` gains `DELETE`; `targetSeq` (long ≥ 1, the seq a DELETE event deleted) and `deletedAt` (date, on a deleted message) are optional. A deleted message keeps its seq, sender and `clientMsgId` but loses `bodyEnc`, `keyVersion` and `media`. A DELETE event has no body; its `clientMsgId` is `delete:<targetSeq>`, a prefix sends may not use, so the dedupe index allows one event per target.
- `featureFlags` (story 5.1, M011): `_id` (flag name, 1–64, `^[a-z0-9][a-z0-9.-]*$`), `enabled` (bool), `percent` (int 0–100: in mongosh write `NumberInt(30)`, a bare number is a double and fails validation), `allowUsers` (string array ≤ 1000), `updatedAt` (date), all required. Read whole by every pod; no index beyond `_id`.
- `conversationKeys` (story 4.2, M009): `conversationId` (ObjectId), `version` (int/long ≥ 2), `wrappedDataKey` (binData), `kekId` (string: first 8 bytes of SHA-256 of the master key that wrapped it, hex), `createdAt`, all required.
  Versions are created by insert only; a duplicate `{conversationId, version}` means another node won, and the loser re-reads with majority read concern. The only update is a re-wrap, conditional on the expected `kekId`.
- `conversations`: `type` enum; `members` array of 2–256 items; DIRECT conversations have exactly 2 members. `summaryEnabled` (bool, optional, absent = false; story 5.2, M012, a full copy of M006's schema): set only by a group ADMIN through one `findOneAndUpdate` guarded by `type: GROUP` and `$elemMatch {userId, role: ADMIN}`.
  Member changes are a compare-and-set on `membersVersion` (absent = 0) with a pipeline update, so fields other modules keep on a member (receipt cursors) survive.
  Conversations only gain user ids present in `users` (story 3.0); the check is in the service, not the validator.
  Each member carries `joinedSeq` (long ≥ 0, required by the validator after the M005 backfill): the conversation's `lastSeq` when the member was added, read from `$lastSeq` inside the same pipeline update, so no send can slip between the read and the add. Creation sets 0. A member removed and added again gets a fresh `joinedSeq` (story 1.5).

| Index | Purpose |
|---|---|
| `messages {conversationId:1, seq:-1}` UNIQUE | History pages, sync range reads, no two messages with one seq |
| `messages {conversationId:1, senderId:1, clientMsgId:1}` UNIQUE | Dedupe of retries |
| `messages {deletedAt:1}` partial (exists) | Cleanup job: tombstones older than the retention |
| `messages {"media.key":1}` partial (exists) | Orphan media sweep: does a message still point at this object (story 5.3, M014) |
| `BATCH_JOB_INSTANCE {jobName:1, jobKey:1}` UNIQUE | One instance per job per night: the lock between pods (story 5.3, M013) |
| `BATCH_JOB_EXECUTION {jobInstanceId:1}` UNIQUE partial (status STARTING/STARTED/STOPPING) | At most one running execution per instance, so a restart cannot run twice (M013) |
| `conversations {"members.userId":1, updatedAt:-1}` | Conversation list, sync |
| `conversations {directKey:1}` UNIQUE sparse | One DIRECT conversation per pair (`directKey` = sorted userIds) |
| `conversationKeys {conversationId:1, version:1}` UNIQUE | One data key per conversation version; latest = highest version |
| `conversationKeys {kekId:1}` | Re-wrap pass finds keys still under the previous master key |
| `devices {userId:1}` | Fan-out lookup fallback |
| `users {nameLower:1, _id:1}` | Directory name prefix search: an anchored, quoted regex becomes an index range (story 3.0, M007) |

## 3. Rules that must not be undone
1. **Seq comes only from `$inc` on `conversations.lastSeq`**, never from the client and never from `count()`.
2. **Ack only after the insert is acknowledged** (`WriteConcern.MAJORITY` in prod).
   Story 6.6: it is the only write of a send that waits for the journal. The seq `$inc` before it is `w: 1`: it comes earlier in the same oplog,
   so the insert's ack covers it. **This holds for a one-member replica set, as deployed.** Before adding a member, put the `$inc` back to
   majority: a failover between the two writes could hand a seq out twice. Receipts are `w: 1` too: a crash can lose the last ones, and the
   next receipt repairs the cursor.
3. **Receipts use `$max`**, so a late DELIVERED never lowers a READ cursor and cursors never go backwards.
   One `updateOne` per receipt (story 2.2): the filter holds the membership (`members.userId`) **and** `lastSeq >= upToSeq`, so a client cannot
   mark messages read before they exist; READ raises `lastReadSeq` and `lastDeliveredSeq` together (read implies delivered). `updatedAt` is not
   touched (a read must not reorder the conversation list). Only a receipt that moved a cursor is fanned out.
4. **Bodies are stored encrypted** (`bodyEnc`, `keyVersion`); plaintext is never written, including in logs.
   All bodies: AES-256-GCM, conversation id as AAD, layout IV(12) ‖ ciphertext ‖ tag.
   `keyVersion: 1` (story 1.4): sealed under `HDRA_MASTER_KEY` directly; still readable (current master key, then `HDRA_MASTER_KEY_PREVIOUS`).
   `keyVersion ≥ 2` (story 4.2): sealed under the conversation's data key of that version in `conversationKeys`, wrapped by the master key with AAD `hdra-dek|conversationId|version`. New bodies always use the latest version; every version stays readable, so a data key is never deleted.
5. Gaps in seq are legal. Code must never assume `seq` is contiguous.
6. **History and sync return only `seq > joinedSeq`** of the caller's member entry, so a member never reads what was sent before they joined (story 1.5). Sync (3.1) reads the caller's conversations through `members.userId_updatedAt`, projecting only `lastSeq` and each member's `joinedSeq` and cursors, then reads messages forward on `{conversationId, seq}`.
7. **Delete for everyone is one multi-document transaction** (story 4.4, the first one): conditional tombstone on the message (sender, TEXT/IMAGE, not deleted), then `$inc` of `lastSeq` (rule 1 still holds), then the DELETE event insert. Majority commit, `maxCommitTime` 2 s. The conditional tombstone is the race guard: of two concurrent deletes, the second hits a WriteConflict, reruns, matches nothing and writes nothing. Our own retry loop (4 attempts, short jittered backoff; 2 commit retries on an unknown result) answers BUSY (503) rather than holding the request for the driver's 120 s. Store objects are removed only after the commit. History hides DELETE events in the query and shows tombstones with `deleted: true`; sync returns both. Integrity tests need a replica set (Testcontainers `.withReplicaSet()`).

8. **Hard delete is the cleanup job's only, and only of tombstones** (story 5.3). `deletedMessagesJob` removes messages whose `deletedAt` is older than 30 days (`hdra.jobs.deleted-retention`), filtered again on `_id` **and** `deletedAt < cutoff` in the delete itself, so no live message can go. DELETE events have no `deletedAt` and are kept: sync and long-offline clients still need them, and the seq gap the removed tombstone leaves is legal (rule 5). Removing a tombstone frees its `clientMsgId` for the dedupe index (accepted, security doc §8).
9. **Spring Batch metadata lives in `BATCH_*` collections** (story 5.3, M013, Batch 6's `schema-mongodb.js` plus the two unique indexes above). Batch writes them through its own `MongoTemplate` (map-key dots stored as `_._`, the app's conversions); no other module reads or writes them. Each night is one job instance per job, its only identifying parameter `runDate`; cutoffs count back from that date's midnight, so a restart sees the same items.

## 4. Integrity tests (Testcontainers)
Duplicate seq rejected · duplicate clientMsgId rejected · a third DIRECT member rejected by the validator · `$max` cursor never decreases · a member added at `lastSeq` N has `joinedSeq` N · the backfill gives pre-1.5 members `joinedSeq` 0 · two concurrent deletes of one message store one event · a delete that fails after the tombstone leaves the message intact · the cleanup job removes only tombstones past the retention (not DELETE events, live messages or a tombstone exactly at the cutoff) · a second live execution of one Batch instance is refused.

## 5. Redis keys
`route:{userId}` hash deviceId → nodeId, **per-field** TTL 60 s (`HEXPIRE`, Redis ≥ 7.4) set on auth and refreshed on every ping; at auth one Lua script admits the device only if it is already a field or the user has fewer than 5 live devices (story 4.3). `HLEN` still counts fields that expired but were not yet deleted, so at the cap the script confirms with `HKEYS`, which skips them;
removed on close only if the field still names this node (Lua compare-and-delete), so a reconnect on another node survives the old close ·
presence (story 2.3) has no key of its own: a user is online while `route:{userId}` holds a device ·
`lastseen:{userId}` epoch ms, set in the same script as every route assign (auth, ping) and on close, TTL 30 days ·
`hdra:rl:{class}:{userId}` Bucket4j state, expires once the bucket would be full again (story 4.3) ·
`hdra:ai:quota:{userId}:{yyyy-MM-dd}` AI summaries taken that UTC day (story 5.2): one Lua script increments only below the limit (10) and sets a 48 h TTL on a new key; a failed provider call DECRs the same key. Redis down fails closed (503) · channel `hdra:node:{nodeId}` (typing travels it too: no `hdra:typing` channel)
(pub/sub ignores the DB index, so channels are prefixed: Redis is shared with Nuzul). Payloads on `hdra:node:*` carry ciphertext only (story 2.1).

## 6. Client store (web, Dexie)
`messages` keyed `[conversationId+seq]`; `cursors` and `readState` per conversation. Version 3 (story 4.4) adds the index `[conversationId+targetSeq]`, so a message that arrives after its DELETE event finds the event and is stored as a tombstone; only events carry `targetSeq`, so the index holds only them. Deletes apply in any order: an incoming event or tombstone buries a held message, and a held event makes an incoming target a tombstone. Each store write (messages, cursor, read state) is one Dexie read-write transaction, so tabs cannot interleave a check and a write; listeners and the in-memory hole/gap bookkeeping change only after it commits. DELETE events count toward the cursor but are never shown, previewed or counted as unread.

## 7. Backups and restore (story 6.2)
- **What.** Nightly at 02:15 UTC, `mongodump --oplog --gzip --archive` of the whole instance (one replica-set member, so the dump reads the primary), as a user with only the built-in `backup` role. `--oplog` makes it one point in time though writes go on during the dump. The archive goes to `s3://hdra-backups-<suffix>/mongodump/<UTC time>.archive.gz`, kept 30 days. RPO 24 h; RTO is the restore time of one archive (minutes at portfolio size).
- **The backup user** is created by the rs-init Job after initiate, only once it sees a writable primary, and left alone if it exists (the Job is safe to rerun). Its credentials are optional keys of `hdra-mongo`.
- **Restore** with `mongorestore --oplogReplay --gzip --archive`, whole archive: `--oplogReplay` refuses namespace filters, so a partial restore goes to a scratch instance first. The drill in `deploy/README.md` restores into the `hdra-restore` namespace and compares counts.
- **Checked locally (2026-12-21)** on a keyfile + auth replica set: the backup user cannot write; dump, then restore of 500 messages kept the max seq, the conversation's `lastSeq`, the unique `{conversationId, seq}` index and the users. Indexes and validators come back with the dump, and so does the `migrations` collection, so the runner treats a restored database as already migrated.
