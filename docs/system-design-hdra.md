# System Design: Hdra (هضرة) — real-time chat platform

> Structured with the five-step framework from Hayk Simonyan's *Design Software Systems Like a
> Senior Engineer* (WhatsApp section, 1:50:45–3:11:14): clarify requirements → data and API →
> high-level architecture → scale and reliability → trade-offs and extensions.
> Owner: System Designer · Status: approved in principle by the owner on 2026-11-16 ("do it"); review before Sprint 1

---

## Step 1 — Clarify requirements

### Functional (v1)
1. **1:1 and group conversations** (groups of up to 256 members, with admin and member roles).
2. **Text and image messages**, with history paginated backwards.
3. **Receipts**: sent (server ack), delivered and read, per member. Groups show "read by N".
4. **Presence and typing**: online / last seen, and a typing indicator.
5. **Multi-device**: up to 4 devices per user, all receiving every message, with read state synced across them.
6. **Offline delivery**: a device that was offline gets everything it missed, in order, on reconnect.
7. **AI catch-up**: "summarise what I missed" in a group (Spring AI), behind a feature flag and opt-in per group.

### Out of scope (YAGNI)
Voice/video calls, stories, phone-number sign-up, Signal-protocol E2E (see trade-offs), mobile push (v1 stubs a `PushPort`).

### Non-functional targets
| Concern | Target |
|---|---|
| Latency | Sender ack p99 < 200 ms; delivery to an online recipient p99 < 500 ms |
| Delivery | **At-least-once on the wire, exactly-once on screen** (client `clientMsgId` dedupe + server unique index) |
| Ordering | **Total order per conversation** through a server-assigned `seq`. No global order is needed. |
| Durability | The sender gets an ack only **after** the message is persisted |
| Availability | 99.9 %. A gateway node dying costs a reconnect, never a message |
| Privacy | TLS in transit; message bodies encrypted at rest (envelope AES-GCM); Loi 09-08 |

### Capacity math (designed for; the demo runs far smaller)
- 10 M DAU × 40 messages/day = **400 M messages/day ≈ 4.6 k/s on average, ~50 k/s at peak**.
- Text at about 150 B with metadata = **60 GB/day**, about 22 TB/year. Shard by conversation.
- Concurrent connections at 30 % of DAU = 3 M. At ~50 k WebSockets per gateway node that is **~60 gateway nodes**, so the gateway must be stateless apart from its sockets.
- Media: 5 % of messages × 200 KB = **4 TB/day**. S3 + CloudFront; the app never proxies bytes.
- Fan-out: average group of 8 with 2 devices each gives about 16 deliveries per message, **~800 k pushes/s at peak**. Fan-out happens off the write path.

---

## Step 2 — Data and API layer

### MongoDB collections
```
conversations { _id, type: DIRECT|GROUP, title, members: [{userId, role, joinedAt, joinedSeq,
                lastDeliveredSeq, lastReadSeq, muted}], lastSeq, lastMessage{seq, preview, senderId, at},
                summaryEnabled, updatedAt }
  idx: { "members.userId": 1, updatedAt: -1 }

messages      { _id, conversationId, seq, senderId, senderDeviceId, clientMsgId, type: TEXT|IMAGE|SYSTEM,
                bodyEnc (AES-GCM ciphertext), keyVersion, media{key, thumbKey, mime, size, w, h},
                createdAt, deletedAt }
  idx: UNIQUE { conversationId: 1, seq: -1 }              -- history + ordering
       UNIQUE { conversationId: 1, senderId: 1, clientMsgId: 1 }   -- dedupe
  shard key (designed): { conversationId: "hashed" }

devices       { _id: deviceId, userId, name, lastSeenAt, cursors: { <conversationId>: seq } }
users         { _id: token subject, name, nameLower, email, createdAt, updatedAt }   -- story 3.0 directory
  idx: { nameLower: 1, _id: 1 }                          -- name prefix search
conversationKeys { conversationId, version, wrappedDataKey, kekId, createdAt }   -- envelope encryption (story 4.2)
featureFlags  { _id: name, enabled, percent, allowUsers[] }
```

### Sequence assignment: ordering in one atomic step
`findOneAndUpdate({_id: convId, "members.userId": sender}, {$inc: {lastSeq: 1}}, {returnDocument: AFTER})`
This returns the new `seq` and checks membership in the same operation. The message is then inserted with that `seq`.
If the insert fails after the increment, a **gap** is left. Gaps are legal: clients treat a missing seq as "ask the server", and the server answers "no such message" (see gap repair).

### Dedupe
If the client resends with the same `clientMsgId`, the unique index rejects the insert. The server returns the **original** `{seq, serverTs}` ack. A retry never creates a duplicate.

### Sync and offline delivery
Each device keeps a cursor per conversation (`lastSeq` seen).
`POST /api/v1/sync {cursors}` returns, for every conversation of the user with `lastSeq > cursor`, up to 200 messages after the cursor, plus a `hasMore` flag.

Story 3.1 fixes the details:
- **Request:** `{"cursors": {conversationId: seq}}`, at most 1,000 entries, each seq ≥ 0. An empty or missing map means "anything new".
- **Which conversations:** every one of the caller's conversations with messages after the cursor, plus every one the client sent a cursor for (so its read state refreshes). A conversation without a cursor counts from the caller's join point; a cursor below the join point is raised to it.
- **Per conversation:** `conversationId`, `lastSeq`, `messages` (oldest first, ≤200), `hasMore`, and `readState {myLastReadSeq, members:[{userId, lastDeliveredSeq, lastReadSeq}]}` for the other members. The read state is what repairs ticks and unread counts after time offline.
- **Budget:** at most 1,000 messages per response, most recently updated conversations first. A top-level `hasMore` means "call again with the new cursors". Conversations returned only for their read state (asked about, nothing new) are capped at the 100 most recently updated, which bounds the response for a member of many large groups; older quiet ones refresh their ticks once they see activity. This cap does not set `hasMore`, since asking again would return the same ones.
- **Authorization:** membership comes from the caller's own conversations, never from the request. A cursor for an unknown, malformed or foreign conversation is ignored, so the answer is identical to one without it.
- **Cursor rule:** the client's cursor is the highest seq it has actually received, never the `lastSeq` in a response. `lastSeq` is informational: it can count a seq that is reserved but not yet stored, or one lost to a legal gap, so advancing to it could skip an in-flight message.
- **Limit:** only the caller's 1,000 most recently updated conversations are considered per call; a device that needs older ones finds them through `GET /conversations`.
- **Cost:** one indexed `findAfter` per conversation that is behind, run in sequence, so a reconnect after a busy day can make up to 1,000 small queries. Accepted for now; if metrics show it, batch with `$in` or cap the conversations read per call. Request bodies are bounded by `@Size` only after parsing; a server-wide request-size limit belongs to the hardening story (6.x).
This is called on every (re)connect and whenever the client detects a seq gap. **The live socket is an optimisation; sync is the source of truth.**

### Real-time protocol (WebSocket, JSON frames, `/ws`)
| Direction | Frame |
|---|---|
| C→S | `auth {accessToken, deviceId}` (first frame, within 5 s; tokens never go in the URL) |
| S→C | `authenticated {userId}` (reply to a valid `auth`) · `error {code}` for a bad frame after auth: `MALFORMED`, `UNKNOWN_TYPE`, `INVALID`, `ALREADY_AUTHENTICATED` |
| C→S | `send {clientMsgId, conversationId, messageType, body}` for TEXT, or `send {clientMsgId, conversationId, messageType: IMAGE, mediaId, w, h}` (story 4.1; no `body`; `mediaId` from presign, `w`/`h` ≥ 1 are the client's claim until the thumbnail job measures them) (`messageType`: `type` is the frame discriminator; `body` 1–4000 chars, not blank; `clientMsgId` ≤ 64) |
| S→C | `ack {clientMsgId, seq, serverTs}` (`serverTs` epoch ms) · `error {clientMsgId, code}`: `NOT_MEMBER` (also an unknown conversation), `RATE_LIMITED`, `UNAVAILABLE` (retry with the same clientMsgId) |
| S→C | `msg {conversationId, seq, senderId, clientMsgId, messageType, body, serverTs, media?}` (story 2.1; to every online device of every member except the sending device, which has the ack). IMAGE carries an empty `body` and `media {id, mime, size, w, h}` (story 4.1; `id` is the media id, never the store key; history and sync carry the same `media`). DELETE (story 4.4) carries `targetSeq` and an empty `body`, and goes to every device of every member, the deleter's included (the request came over REST, from no device) |
| C→S | `receipt {conversationId, upToSeq, kind: DELIVERED|READ}` (story 2.2; `upToSeq` ≥ 1; no reply; a non-member or `upToSeq` above `lastSeq` changes nothing) |
| S→C | `receipt {conversationId, userId, upToSeq, kind}` (only when a cursor moved; to every member's online devices whose `joinedSeq` < `upToSeq`, except the reporting device). Unordered between nodes and against `msg`: clients apply it with max() per (conversation, user, kind), READ raising delivered too, and accept a seq they have not received yet |
| C→S | `typing {conversationId}` (story 2.3; ephemeral, no reply; a non-member's is dropped silently) |
| S→C | `typing {conversationId, userId}` (to the other members' online devices, never the typist's own; at most one per user and conversation every 3 s per node; clients hide it after 5 s) |
| S→C | `conversation {conversationId}` (story 7.1; a group was created, or its members or roles changed; to every online device of the members before and after the change, whoever was removed included). It carries nothing else: the client re-reads `GET /conversations`, where membership is checked, and syncs for the cursors. A missed one is repaired by the refresh on the next connect; older clients drop the unknown type |
| C↔S | `ping`/`pong` every 25 s |

Close codes (story 1.3): **4401** no/invalid auth within the deadline, a frame before auth, or token expiry (reconnect with a fresh token) ·
**4409** replaced by a newer socket from the same device · **4429** too many connections: the user already has 5 live devices (story 4.3; `hdra.gateway.max-sockets-per-user`), so retry slowly until one closes · **1009** frame over 16 KB · **4503** retry with backoff: tokens cannot be verified right now (identity provider down), or the node is shutting down (story 6.1, reason "server restarting"). A socket silent for 60 s is closed (two missed pings).

### REST (`/api/v1`, OpenAPI)
`POST /conversations` (direct or group) · `GET /conversations` · `PATCH /conversations/{id}/members` · `PATCH /conversations/{id}/members/{userId}` ·
`GET /conversations/{id}/messages?beforeSeq&limit` · `GET /conversations/{id}/presence` · `POST /sync` · `GET /users?q&limit` · `POST /media/presign` ·
`GET /media/{conversationId}/{mediaId}?variant=full|thumb → {url, expiresAt}` (story 4.1; JSON, not a 302, because an `<img>` cannot carry a bearer token; `thumb` falls back to `full` until a thumbnail exists) ·
`PATCH /conversations/{id} {summaryEnabled}` (story 5.2: group ADMIN only; 403 non-admin, 409 DIRECT, 404 outsiders) · `POST /conversations/{id}/summary?afterSeq=` (story 5.2: 404 non-member → 409 DIRECT or not opted in → 403 flag `ai-summary` off → 200 `{summary: null, messageCount: 0}` when nothing is unread → 429 at 10/user/UTC day with `Retry-After` to midnight → 503 + `Retry-After` when the provider is down, slow (20 s) or the breaker is open, quota refunded; else 200 `{summary, messageCount, fromSeq, toSeq}`. `afterSeq` is the read cursor the client held when the chat opened, never earlier than the caller's `joinedSeq`) · `GET /flags → {flags:[names on for me]}` · `GET /admin/flags`, `PUT /admin/flags/{name} {enabled, percent 0–100, allowUsers ≤ 1000}` (story 5.1, `platform-admin` only) · `DELETE /conversations/{id}/messages/{seq}` (story 4.4: the sender deletes for everyone within 1 h; 204, also when already deleted; 404/403/409; 503 + `Retry-After` when busy; see the flow below and security doc §8)

Conversation endpoints (story 1.2). Errors are RFC 9457 `application/problem+json`; user ids are Keycloak subjects matching `[A-Za-z0-9_.@-]{1,64}`.

| Endpoint | Body | Result |
|---|---|---|
| `POST /conversations` | `{type:"DIRECT", peerId}` | 201 new, or 200 with the existing conversation for that pair (race-safe through `directKey`) |
| `POST /conversations` | `{type:"GROUP", title (1–100), memberIds}` | 201; the creator is `ADMIN`, the others `MEMBER`; 2–256 members |
| `GET /conversations?limit=50` | — | The caller's conversations by `updatedAt` desc; `limit` 1–100 |
| `PATCH /conversations/{id}/members` | `{add:[], remove:[]}` | 200 updated conversation. Only `ADMIN` changes others (403); any member may remove themselves; the last admin cannot leave, size stays 2–256, DIRECT never changes (409); non-member 404 |
| `PATCH /conversations/{id}/members/{userId}` | `{role:"ADMIN"}` | Story 7.1: 200 updated conversation, also when they already were an admin. Only `ADMIN` (403); target not in the group 404; DIRECT 409; non-member 404. `ADMIN` is the only role to give: there is no way back but removal |

Response shape: `{id, type, title, members:[{userId, role, name}], lastSeq, updatedAt}`. `name` (story 3.3) is the member's directory
display name, or the user id for someone the directory does not know; one directory query per response.

Users (story 3.0): every authenticated REST call (a filter after Spring Security) and every WebSocket `auth` frame records the caller from
the token in `users`: `name` is the `name` claim, else `preferred_username`, else the subject, at most 100 characters; `email` is stored, never
returned. Each node skips a repeat write for an hour unless the name or email changed; a failed write is logged and never fails the request.
`GET /users?q&limit` finds users whose name starts with `q` (trimmed, case-insensitive, 2–64 characters, matched as text), never the
caller, sorted by name; `limit` 1–20, default 20; response `{users:[{id, name}]}`. Conversations only gain users who are in the directory:
an unknown `peerId`, `memberIds` entry or added member is a 400 naming them (up to 10); removals are never checked, and an existing DIRECT
conversation is returned even if the peer is no longer known. Users who were members before story 3.0 are not backfilled: they are recorded
on their next request or socket auth (demo data only).

History (story 1.5): `GET /conversations/{id}/messages?beforeSeq&limit` returns the caller's visible messages, newest first.
`beforeSeq` (≥ 1, exclusive) is optional and absent means "from the newest"; `limit` 1–100, default 50. Only `seq > joinedSeq` of the caller's
member entry is returned (database doc §3.6). Non-member or unknown id: 404. Response
`{messages:[{seq, senderId, clientMsgId, type, body, unreadable, createdAt}], nextBeforeSeq}`: `nextBeforeSeq` is the
lowest seq on a full page, else null. A body that does not decrypt comes back as `body: null, unreadable: true` and the rest of the page is served.

Presence (story 2.3): `GET /conversations/{id}/presence` returns `{members:[{userId, online, lastSeenAt}]}` for the caller's fellow
members (the caller is not listed). `online` = the user has a live device route; `lastSeenAt` (ISO instant, null if never seen in 30 days)
is the last auth, ping or close on any device, so it is at most one ping interval stale after a node dies. Clients ask when a chat opens and
every 30 s while it stays open; no push (story 2.3 option A). Non-member or unknown id: 404.

### Storage choices
| Store | Holds | Why |
|---|---|---|
| **MongoDB 7** (replica set) | Conversations, messages, devices, keys, flags | Append-heavy, document-shaped messages, shards by conversation; replica set gives change streams and transactions when needed |
| **Redis 7** | Presence (TTL keys), device→node routing, pub/sub to gateway nodes, rate-limit buckets | Ephemeral, sub-millisecond |
| **Kafka** | `hdra.chat.messages` (keyed by conversationId → per-conversation order). Thumbnails are a second consumer group, `hdra-media`, on the same topic (story 4.1), so there is no media topic | Durable fan-out decoupled from the send path; replayable. No receipts topic (story 2.2): cursors are durable in Mongo and sync is the source of truth, so a receipt is pushed through an in-process event and the Redis node channels |
| **S3 + CloudFront** | Images and thumbnails | Presigned PUT; signed CloudFront GET URLs, since media is private |

---

## Step 3 — High-level architecture

```
 React SPA (IndexedDB cache + pending-send queue)
     │ wss://              │ https:// (REST, sync, presign)
     ▼                     ▼
 Traefik ingress (k3s) ── no sticky sessions needed
     ▼
 hdra-app × N  (Spring Boot 4, modular monolith; every pod runs all modules)
  ├─ gateway     WebSocket sessions on this node; registers device→node in Redis
  ├─ messaging   seq assignment, dedupe, persist, encrypt → ack → publish Kafka
  ├─ fanout      Kafka consumer: members → online devices → Redis PUBLISH node:{nodeId}
  ├─ receipts    $max on member cursors → fan-out to sender's devices
  ├─ presence    members-only presence endpoint (online + last seen from the gateway's Redis routes)
  ├─ media       presign, view URLs, thumbnail consumer (group hdra-media; Thumbnailator) → S3, status → messaging
  ├─ ai          Spring AI ChatModel behind AiSummaryPort: summarise unread messages (flagged, opt-in, quota, breaker)
  └─ jobs        Spring Batch: cleanup of deleted messages, orphan media, key rotation
     │          │           │           │
  MongoDB     Redis       Kafka     S3/CloudFront     Keycloak (OIDC)
```

### Flow: Amina sends "Salam" to a group from her phone; Youssef has a laptop online and a phone offline
1. Phone → `send {clientMsgId: c1}` → node A. A rate-limit check runs, then membership + `seq = 42` in one atomic update, then the encrypted insert.
2. Node A → `ack {c1, 42}` to Amina's phone (p99 < 200 ms). The message is now durable.
3. Node A publishes `MessageStored` to `hdra.chat.messages` (key = conversationId), carrying the ciphertext, never the plaintext. Fire-and-forget: a failed publish is logged and the ack stands.
4. A fan-out consumer (any node) loads the members, then the online devices from Redis: Youssef's laptop on node B and Amina's own laptop on node C.
   It publishes one payload per node to `hdra:node:B` and `hdra:node:C` (target devices + ciphertext); each node decrypts once and pushes `msg` frames.
5. The laptop shows the message and sends `receipt DELIVERED upTo 42`. The sender sees ✓✓.
6. Youssef's phone reconnects an hour later and calls `sync {conv: 41}`, which returns seq 42. Nothing is lost and nothing arrives out of order.

### Flow: Amina deletes "Salam" (seq 42) for everyone (story 4.4)
1. Phone → `DELETE /api/v1/conversations/{id}/messages/42`. Checks: member and seq ≥ join point (else 404), sender (403), TEXT/IMAGE within 1 h (409).
2. One transaction: seq 42 becomes a tombstone (body and media removed, `deletedAt` set), `lastSeq` → 57, DELETE event `{seq 57, targetSeq 42}` inserted. Then 204; an image's objects leave the store after the commit.
3. The event is published as `MessageStored` like any message; fan-out pushes `msg {messageType: DELETE, targetSeq: 42}` to every online device of every member, Amina's phone included.
4. Each client stores the event (it fills seq 57 for the cursor, never shown) and turns 42 into "This message was deleted". If the event arrives before 42 itself, 42 is stored already deleted.
5. A device offline during all this gets both by sync: 42 with `deleted: true` and the event 57. History never returns the event.

---

## Step 4 — Scale and reliability

### Failure handling
| Failure | Behaviour |
|---|---|
| Gateway node dies | Clients reconnect with exponential backoff plus jitter to any node, then `sync` from their cursors. Routing entries expire with a 60 s TTL. |
| Kafka publish fails after the ack | The message is in Mongo, so the recipient misses only the *live* push. **Gap repair** fixes it: the next message shows seq 44 after 42, so the client syncs, and periodic sync runs every 60 s while idle. |
| Redis down | The presence endpoint answers 503 and clients show presence as "unknown"; typing is lost. Fan-out cannot route, so clients fall back to 10 s polling sync (degraded but correct). |
| Mongo primary failover | Writes block for a few seconds, and the client's pending queue retries with the same `clientMsgId`, so there are no duplicates. |
| Slow consumer / huge group | Fan-out partitions scale with the consumer group; a 256-member cap bounds per-message work |
| AI provider down or slow | A Resilience4j breaker (window 10, ≥ 5 calls, 50 % failures, open 30 s) and a 20 s timeout on a virtual thread return 503 "summary unavailable" and refund the quota; an empty answer counts as a failure; chat itself is unaffected |

### Rate limiting and abuse
Bucket4j on Redis, per user and global: 20 messages burst and 120/min; REST by route class (search, presign, write, read; security doc §7); 5 live devices per user (4429); 10 summaries/day per user; presign limited to 5 MB `image/*`.

### Encryption
TLS end to end. Bodies are encrypted at rest with **envelope encryption**: each conversation has an AES-256-GCM data key, wrapped by a master key (env in v1; **AWS KMS** in the extension), and `keyVersion` allows rotation.
Rotating a data key adds a version (old bodies keep theirs); rotating the master key re-wraps data keys only (security doc §5).
A DB dump alone reveals no message text.

### Sharding and cleanup (designed; demo is a single replica set)
Shard `messages` by hashed `conversationId`, so a conversation's history stays on one shard and history queries hit one shard. A hot giant group is the limit, and the 256-member cap bounds it.
Nightly Spring Batch jobs hard-delete soft-deleted messages after 30 days, remove orphan media with no message after 24 h (full images and `{key}-thumb` thumbnails: a thumbnail can be written after a delete removed its image, story 4.4).
Built in story 5.3 (`ma.hdra.jobs`): at 03:30 UTC (`hdra.jobs.cron`) every pod with `HDRA_JOBS_ENABLED` starts `deletedMessagesJob` then `orphanMediaJob`, each a chunk step of 500 items. The job repository is MongoDB (Batch 6), and its unique indexes are the only lock: the first pod creates tonight's instance and its execution, the others get "already running" or "already complete" and skip. A run left STARTED by a dead pod with no update for 2 h is recovered (marked FAILED) and restarted at the next start that night. Readers keep no position: the messages reader always reads the oldest tombstones left (the writer removed the last chunk), and the media reader lists `media/` again from the start, so a restart repeats only cheap reads. The media writer makes one `$in` lookup on `media.key` and one S3 DeleteObjects per chunk; keys outside the `media/{conversationId}/{uuid}[-thumb]` layout are never deleted. `hdra.jobs.removed{job}` counts what went; Batch's own observations time each run. Key re-wrap on master rotation runs in-process (story 4.2) while `HDRA_MASTER_KEY_PREVIOUS` is set.

### Observability
OpenTelemetry traces span WebSocket frame → Mongo → Kafka → fan-out → push, with `traceId` carried in the Kafka headers.
Metrics: `ws_connections`, `msg_ack_latency`, `msg_delivery_latency` (server-side, from the message's `createdAt` to handing it to the sockets of the node that pushes it; not the Kafka timestamp, so the node payload stays unchanged), `fanout_lag`, `sync_gap_repairs_total`, `ratelimit_rejections_total`.
Grafana dashboard JSON in the repo (`deploy/helm/hdra/files/dashboards`). Logs via Loki. The stack is Nuzul's, shared (devops doc, story 6.3).

### Feature flags and rollouts
A `featureFlags` collection with percentage rollout (hash of userId) gates the AI summary and new protocol frames.
Story 5.1: a user is in when listed in `allowUsers`, or when the first 4 bytes of SHA-256(`flag:userId`) mod 100 < `percent` (salting with the flag name gives each flag its own cohort); `enabled:false` beats both. Each pod caches the flags for 30 s (`hdra.flags.cache-ttl`) with one reloader; if Mongo fails it keeps the last flags and retries after 5 s. An admin change invalidates the local cache and publishes the flag name on the Redis channel `hdra:flags:changed`, so every pod reloads at once (a publish failure is logged and does not fail the change); a lost message costs at most one TTL. Rollouts on k3s are rolling updates with draining (story 6.1): readiness drops, `preStop` waits 10 s for Traefik to drop the pod, then the gateway refuses new sockets and closes open ones with close code 4503 ("server restarting", no `reconnect` frame: the close code is the signal). Clients reconnect with backoff to another replica and `sync` from their cursors.

---

## Step 5 — Trade-offs and extensions

| Decision | Chosen | Gave up | Why |
|---|---|---|---|
| Message store | MongoDB | Cassandra/ScyllaDB (what Messenger and Discord-style systems use at extreme scale) | Asked for in 13 of 53 Java offers; fine to tens of TB with sharding; one store for metadata too |
| Storage fan-out | One log per conversation + per-device cursors | Per-recipient inbox copies | 1 write instead of N; sync is a range read. Costs: unread counts are computed from `lastSeq - lastReadSeq` |
| Live fan-out | Kafka → Redis pub/sub to the owning node | Direct node-to-node gRPC | No service mesh; Redis is already needed for presence |
| Delivery guarantee | At-least-once + dedupe + seq gap repair | Exactly-once Kafka transactions | Simpler, and correct end to end, since the client is the final arbiter |
| Encryption | Server-side envelope encryption | Signal-protocol E2E | E2E is a multi-month project, and it rules out server-side features such as the AI summary. Stated openly in the interview. |
| Service shape | Modular monolith, horizontally scaled | Separate gateway and messaging services | Same pod image; scaling gateway separately is a later deployment split |
| Auth on WebSocket | First-frame token | Token in the query string | Query strings end up in proxy logs |

### Extensions (ranked)
1. Web Push notifications (`PushPort` adapter). 2. AWS KMS for the master key. 3. Separate gateway deployment with HPA on connections.
4. Message search through an encrypted-index design. 5. E2E (Signal double ratchet) for 1:1, with AI disabled in those chats.

---

### System Design Validation Checklist
- [x] NFRs with numbers · [x] capacity math · [x] every store justified · [x] failure modes listed with behaviour
- [x] trade-offs state what was sacrificed · [ ] owner review before Sprint 1
