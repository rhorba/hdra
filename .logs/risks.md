# Risk Log
<!-- Tracks risks identified and their mitigations -->
<!-- Format: ### [YYYY-MM-DD HH:MM] SECURITY/PERFORMANCE/DEPENDENCY — Title -->


### [2026-11-30] [EXECUTE] — Mongock on Spring Boot 4
- Story 1.1 plans Mongock migrations; Boot 4 support unverified. Check before Sprint 1; fallback = small hand-rolled migration runner on MongoTemplate.
- Likelihood: medium · Impact: low
- [2026-11-30] Materialised: no Mongock driver for Boot 4 / Spring Data 5 (last release 2025-03). See decisions.md for 1.1.

### [2026-12-01] Member ids are not checked against real users until story 3.0
- 🟢 choice for 1.2: any well-formed id can be added to a group or DIRECT. Impact low (no data leak; a typo creates an orphan member). Mitigation: story 3.0 user directory.

### [2026-12-01] OCI LB timeout risk does not apply today
- No OCI load balancer exists; WebSockets reach Traefik on the node directly. The spike measures Traefik + OCI conntrack instead; devops doc's "LB idle timeout ≥ 120 s" note to be corrected with spike results.

### [2026-12-01] [CLOSED] WebSocket idle timeouts behind Traefik on k3s
- Spike 0.4 passed: 10 min with 25 s pings and 10 min fully idle, no drop. Re-run if a load balancer is added.

### [2026-12-02] [RISK] — Anonymous socket flood (from 1.3 quality review, L5)
- Unauthenticated sockets live up to 5 s each with no per-IP or global cap; a flood can exhaust Tomcat maxConnections and starve REST.
- Mitigation: per-IP handshake limit with Bucket4j in story 4.3. Severity: low until public exposure.

### [2026-12-02] [RISK] — MigrationRunnerIT lock-timeout flake (pre-existing)
- concurrentReplicasApplyEachMigrationExactlyOnce timed out once after PT2S waiting for the lock on a loaded laptop. Mitigation: raise the test's lock wait if it recurs in CI.

### [2026-12-02] [RISK] — Send limits are per node until 4.3
- A user connected to N nodes gets N × the allowance. Mitigation: Redis-backed Bucket4j in story 4.3.

### [2026-12-06] [RISK] — Story 1.5 follow-ups (backlogged by owner)
- changeMembers takes Member with an ignored joinedSeq (placeholder 0) → introduce NewMember(userId, role); natural fit 2.2. Impact low.
- joinedSeq atomicity vs concurrent sends rests on single-document atomicity; no race IT → add with 2.4 MembershipAuthzIT. Impact medium if someone splits the update.
  - [2026-12-08] CLOSED by `MemberJoinRaceIT` (2.4): 10 rounds of 3 senders racing an add; history, recipientsOf and live pushes match the join exactly. Hand mutant splitting the add into two writes is killed (a pre-join message pushed live). A stale-read stamp is not detectable from outside and is harmless: it only moves the join point inside the window of concurrent sends.
- M006 requires joinedSeq: any future code adding members must set it (validator refuses otherwise — fails loud, not open).

### [2026-12-06] [RISK] — Story 2.1 follow-ups
- Redis ≥ 7.4 required (HEXPIRE per field): shared prod Redis with Nuzul must be 7.4+ → check in 6.1. Impact high if missed (route assign fails → no live pushes; sync still works).
- Route release race (review L5): a release after the guard check can delete a same-node fresh route, or a late assign can point back to an old node; heals on next ping (≤ 25 s), sync covers. Per-session token in Lua deferred.
- authenticated sent before the route write (review L): a message stored in that ms window misses the device until next gap/sync → client (3.2) should sync again after its first pong.
- Cross-node publish order is not seq order; client gap repair handles it. Topic auto-created at startup with replicas from config (prod via Helm 6.1).

### [2026-12-07] [RISK] — Story 2.2 receipts
- Receipts are not rate-limited: each frame is one conditional updateOne (plus fan-out on a move). Revisit with presence/typing (2.3) frame limits. Likelihood low, impact medium.
- NodePayload cross-version compatibility relies on Boot's JsonMapper ignoring unknown properties; no unit test guards it (review L4). A receipt payload reaching a pre-2.2 node is dropped and logged; sync repairs it.
- Receipt fan-out runs on one virtual thread per moved cursor: unbounded, but limited by the receipt rate.

### [2026-12-07] [RISK] — Story 2.3 presence/typing
- Typing and receipts have no per-user frame limit (story 4.3); typing is bounded to one synchronous Mongo read per frame per socket and 3 s per conversation per node.
- Rolling deploy 2.2 → 2.3: older nodes drop typing payloads (logged "node payload dropped"); no data impact.
- Presence is polled (30 s): online/offline can lag that long by design (option A).

### [2026-12-08] Story 3.2 accepted risks
- Token expiry closes the socket (4401) every 5 min (accessTokenLifespan 300) → reconnect + full sync; a server `reauth` frame would avoid it (security doc updated). Revisit with 4.3 or hardening.
- More than 1000 cursor rows: the first 1000 by id are sent, the rest resync from join every time (bounded by 20 pages). Unrealistic for now.
- An UNAVAILABLE/RATE_LIMITED retry flushes all pending sends, so concurrent sends can be stored out of writing order. Strict per-conversation ordering would need one-in-flight sends.
- A legal gap delays the cursor by up to 30 s (HOLE_GRACE_MS) plus the next sync; messages are still shown meanwhile.

### [2026-12-09] Story 3.0 accepted risks
- Display-name impersonation: open Keycloak registration + name-only picker; accepted for v1, revisit with a disambiguator or closed registration.
- Directory scraping without REST rate limits until 4.3 (2-char min, 20 max, no email).
- Email stored ahead of a consumer (approved option A scope); not returned by any API.
- Caller-record upsert is synchronous on first request per user/node/hour; acceptable on virtual threads, make async if auth latency matters.
- Pre-3.0 members not backfilled into users (demo data only); recorded on next sign-in.

### [2026-12-11] [RISK] � story 3.4 residuals
- e2e CI job is continue-on-error; make it required after it stays green for a sprint.
- Local dev DB 'hdra' holds users from the old Keycloak ids (duplicate names in search) after the realm was recreated; owner to drop it if wanted.
- Group 'Read by N of M' panel and group creation UI not built (UX journey 4).


### [2026-12-11] [RISK] � SeaweedFS 4.57 ignores -s3.allowedOrigins
- Preflight echoes any Origin. Local only; presigned signatures still gate uploads. Prod CORS is an S3 bucket policy set by Terraform in 6.2 (must allow only the app origin).


### [2026-12-11] [RISK] � presign not rate-limited until 4.3
- Any member can mint unlimited 5 MB upload URLs; story 4.3 must cover POST /api/v1/media/presign, and 6.2 Terraform needs a lifecycle rule for unreferenced objects (5.3 job covers the rest).


### [2026-12-11] [RISK] - 4.1 thumbnail residuals (accepted lows)
- catch(Error) in ThumbnailService also turns LinkageError/heap-pressure OOM into permanent FAILED (clients fall back to full image). EXIF orientation applied to JPEG only (WebP EXIF ignored). CMYK/YCCK JPEGs end FAILED (needs imageio-jpeg). A later joiner can view pre-join media if they know its UUID (unguessable). Old nodes push IMAGE msg without media during rollout (sync heals). Thumb view makes up to two HEADs.

### [2026-12-14] [RISK] — Closed by story 4.3; residual gaps
- Closed: send limits per node (now global in Redis), directory scraping without REST limits, presign not rate-limited.
- Residual (security §7): Redis outage → per-node limits and no device cap (fail-open by decision); no per-IP handshake limit; receipt/typing frames have no per-user limit; JWT without sub unlimited on REST (unreachable with Keycloak).

### [2026-12-17 10:40] [RISK] — Mongo driver has no socket/server-selection timeouts
- Found in 5.1 quality review: default socketTimeoutMS=0 (infinite), serverSelectionTimeoutMS=30s. A hung connection freezes reloads (flags keep serving stale) and blocks request paths elsewhere.
- Mitigation: set timeouts in MONGO_URI / .env.example (DBA, candidate for 6.x hardening). Severity: low-medium.
