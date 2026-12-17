# Security Baseline: Hdra

Owner: Security Engineer · Status: DRAFT

## 1. Threat model
Assets: message content, membership (who talks to whom), media. Attackers: outsiders, a non-member trying to read a group,
a member spamming, an insider with only a DB dump.

## 2. STRIDE (top risks)
| Threat | Control |
|---|---|
| Spoofing a sender | `senderId` is taken from the authenticated socket session, never from the frame |
| Reading a group you are not in | Membership is checked inside the seq `findAndModify` (send), on every history/sync query (sync takes conversations from the caller's own membership and ignores foreign cursors), and on presign; tests per entry point (`MembershipAuthzIT`) |
| Tampering with order | Seq assigned by the server only |
| Info disclosure via DB dump | Envelope encryption of bodies; master key not stored in Mongo |
| Info disclosure via logs | Frames logged by type and size only; tokens never in URLs |
| DoS: message floods, socket floods | Per-user Bucket4j limits in Redis (send frames and every REST route, §7); at most 5 live devices per user, a 6th closed with 4429; max frame 16 KB; auth deadline of 5 s, then close |
| Media abuse | Presign limited to `image/jpeg|png|webp` and 5 MB, both signed into the URL; the key prefix is bound to the conversation. On send and view, membership is checked before any store HEAD, so a non-member cannot probe whether an object exists; the HEAD then verifies type, size ≤ 5 MB and the conversation's prefix. Thumbnails read at most 5 MB and read the size from the header first, refusing anything over its format's cap without decoding it (decompression bombs): PNG 40 MP (row-by-row decode, bounded by subsampling), JPEG 24 MP (progressive JPEG keeps coefficient buffers in native memory, outside -Xmx, about 120 MB at 40 MP), WebP 16 MP (TwelveMonkeys' lossless VP8L decoder allocates the full-size raster before subsampling). Within the cap they decode subsampled to about 2× the 320 px target, apply the JPEG's EXIF orientation (a malformed EXIF counts as upright), and write a JPEG with no source metadata. An OutOfMemoryError or StackOverflowError in a decoder, or any Error for a record, ends that image as FAILED: an escaping Error would stop the Kafka container and the record would take down every node in turn. Transient store errors are retried by the `hdra-media` listener only, with exponential backoff (5 attempts, 1 s → 27 s, capped at 30 s), then skipped, leaving the message PENDING. View URLs last 10 minutes and are returned as JSON (never a redirect); CloudFront signed URLs replace them later |
| Directory scraping and enumeration (story 3.0) | The realm allows self-registration, so in effect anyone can sign up and search: names are public to the internet. Search needs 2 characters and returns id and name only (never email), at most 20 per call, and limited per user to 10 at once and 60 a minute (§7). Whether an id exists is not secret: ids are unguessable subjects that search already reveals, and a group create answers which ids are unknown |
| Display-name impersonation (story 3.0) | Accepted for v1: a self-registered user can pick any name, and the picker shows only names. Revisit when the UI gets a disambiguator (avatar, verified badge) or registration is closed |
| AI prompt injection from message text | The summary is shown only to the requester, as plain text, never executed or used for actions; the system prompt states the messages are data |

## 3. Authentication
Keycloak realm `hdra`, SPA code flow + PKCE, tokens in memory. The WebSocket uses the first `auth` frame; on token expiry the server closes the socket with 4401 and the client reconnects with a fresh token (story 3.2; a `reauth` frame over the open socket is not built, and with 5-minute access tokens this means a reconnect and sync about every 5 minutes). The SPA renews tokens on demand, one renewal at a time, because refresh tokens rotate.

## 4. Authorisation
Membership is the only permission model, plus group `ADMIN` for member management and the platform role for flags and moderation.
The platform role is the Keycloak realm role `platform-admin` (story 5.1; seeded only on `admin@hdra.local`, never on the e2e chat users). The API maps `realm_access.roles` to `ROLE_<role>` authorities (client roles under `resource_access` are ignored) and requires it on `/api/v1/admin/**`. Every flag change is logged at INFO with the admin's subject and the allow-list size, never the listed user ids. Redis is shared with Nuzul: in production a Redis ACL should let only Hdra's user publish on `hdra:*` channels (`hdra:node:*` routing, `hdra:flags:changed`); spam on the flags channel is bounded to one reload per pod at a time but keeps Mongo busy.

## 5. Data protection
TLS (Traefik + Let's Encrypt); WSS only. AES-256-GCM per-conversation data keys (story 4.2), wrapped by `HDRA_MASTER_KEY` (later AWS KMS); see `database-hdra.md` §3.4.
Key material, wrapped keys, plaintext and ciphertext never appear in logs or error messages: ids, versions, `kekId`s and counts only.

**Master key rotation runbook**
1. Generate a new key (`openssl rand -base64 32`). Deploy with `HDRA_MASTER_KEY=<new>` and `HDRA_MASTER_KEY_PREVIOUS=<old>`.
2. While a previous key is set, every node re-wraps data keys from the old key to the new one at startup and every 10 minutes, logging `rewrapped`, `failed` and `remaining`. Message bodies are not re-encrypted.
3. Remove `HDRA_MASTER_KEY_PREVIOUS` only after every node runs the new config and a run reports `remaining=0` and `failed=0`.
4. Known limit: `keyVersion: 1` bodies (sent before story 4.2) are sealed under the master key itself; once the old key is removed, version-1 bodies sealed under it no longer open. Re-encrypting them is a later story if needed.

A conversation's data key is rotated with `KeyRotation.rotate` (no endpoint yet): new bodies use the next version, older ones still open.
Personal data: `users` stores each user's display name and email from their token (story 3.0). The email is never returned by the API; it is kept for later notification features and is overwritten when the token's claim changes.
Opting a group into AI summaries sends message text to the configured provider. The UI states this when the feature is enabled.

## 6. Dev requirements
Bean Validation on every frame record · Trivy + Dependabot · an authz test for each REST route and frame type (`MembershipAuthzIT`, which fails on an uncovered controller route or frame type; actuator and `/ws` sit outside it and take no conversation id) · no `@CrossOrigin("*")` · every `/api/**` handler carries `@RateLimited` (a test fails otherwise, and an unknown class fails startup).

## 7. Rate limits (story 4.3)
- **Per user, global.** One Bucket4j token bucket per class and user in Redis at `hdra:rl:{class}:{userId}`, so a user spread over several nodes shares one allowance. The user is the token's `sub`, never anything the request says. Classes: `send` frames 20 at once then 120/min; REST `search` 10 then 60/min, `presign` and `write` 10 then 30/min, `read` 60 then 600/min. Over the limit a send gets the `RATE_LIMITED` error frame and REST gets 429 with `Retry-After` and a problem body that names neither user nor class. Nothing is logged with a user id.
- **Changing a limit:** bump `hdra.rate-limits.<class>.version` with any change to `burst` or `per-minute`. Bucket4j replaces a bucket already stored in Redis only when the requested version is higher, so without the bump live users keep the old limit until their key expires; during a rolling deploy the higher version wins.
- **Fail-open (owner decision).** When Redis fails or times out, each node judges with its own bucket of the same size, so during an outage a user on N nodes gets up to N times the allowance. After 3 failures in a row Redis is skipped for 5 s. A WARN (no user id) at most once a minute and the `hdra.ratelimit.fallback` counter show it; recovery is logged once at INFO. The device cap is fail-open too: with Redis down it is not enforced.
- **Device cap.** Checked and claimed in one Lua script on `route:{userId}` at auth; a device already routed is never refused, and pings refresh without the cap. It counts distinct devices, not sockets: `hdra.gateway.max-sockets-per-user` keeps that name, but one device on two nodes counts once. A socket that closes while its claim is in flight gives the slot back; if the same device was live on another node, that node's route is lost until its next ping (≤ 25 s; sync repairs any gap).
- **Known gaps.** A valid token without `sub` passes the REST limit unlimited (Keycloak always sets it). `@RateLimited` takes effect only under `/api/**`. No per-IP limit yet: handshakes and anonymous requests are bounded by the 5 s auth deadline and Security's 401 only. Receipt and typing frames have no per-user limit (typing is throttled to one per conversation per 3 s per node). The 429 body is written by hand, outside `ProblemDetail` rendering, so keep it in step.

## 8. Delete for everyone (story 4.4)
- **Who and when.** `DELETE /api/v1/conversations/{id}/messages/{seq}` (`write` rate class). Only the sender, only a TEXT or IMAGE message, at most 1 h after sending (exactly 1 h still passes). An outsider, an unknown or malformed id, an unknown seq and a seq from before the caller joined all answer the same 404, so the route reveals no more than history does; then not the sender 403; then too old or wrong type 409. Deleting an already deleted message answers 204 even past the hour (a retry must succeed). A transaction that keeps conflicting, or whose commit result stays unknown, answers 503 with `Retry-After: 1`; retrying is safe.
- **What is removed.** In one transaction the message loses `bodyEnc`, `keyVersion` and `media` and gains `deletedAt`; a DELETE event (`clientMsgId` `delete:<targetSeq>`, no body) takes the next seq. After the commit the image and its thumbnail are removed from the store, best effort: a failure is logged without ids of users and the delete still stands. Sends may not use the `delete:` prefix; a message stored before the prefix was reserved can hold the key, and that delete then answers 409 `EVENT_KEY_TAKEN` and writes nothing.
- **Known gaps (accepted).**
  - *Late joiner learns of a delete.* A member added between the message and its DELETE event receives the event (live and by sync) for a message they never saw: they learn that seq N was deleted, not what it said. The seq gap is visible to them anyway (database doc §3.5). The web client stores the event and never shows it (owner decision, 2026-12-15); filtering recipients by `joinedSeq < targetSeq` is a later option.
  - *Live push can be lost; sync repairs it.* A node still on a pre-4.4 build during a rolling deploy reads the event as a TEXT message without body and drops the live push. A commit that succeeded but reported a transient error is retried, matches nothing and answers 204 without publishing, so that delete has no live push. A failed Kafka publish never fails the delete. In each case the next sync (gap repair, reconnect, or the 60 s periodic sync) brings the event and the tombstone.
  - *Ciphertext stays in Kafka.* The original `MessageStored` on `hdra.chat.messages` carries the body ciphertext and is not rewritten. It lives until the topic's retention ends (broker default, 7 days; no topic override yet). It is ciphertext under a data key that is never deleted (§5), so anyone holding both the topic and the keys can read a deleted message for that time. Shorter retention or compaction is a hardening option (6.x).
  - *Validator is loose.* M010 lets `targetSeq` and `deletedAt` appear on any type and does not require `targetSeq` on a DELETE event. The repository is the only writer and always writes the right shape; a stricter `oneOf` schema is deferred.
  - *Leftover objects.* An image's thumbnail written after the delete removed the objects (the thumbnail job raced the delete) is left in the store with no message. The orphan media sweep (story 5.3) must cover `{key}-thumb` objects as well as full images.
