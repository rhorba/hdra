# Decision Log
<!-- Tracks architecture decisions, approach selections, tool choices -->
<!-- Format: ### [YYYY-MM-DD HH:MM] ARCHITECTURE/APPROACH/TOOL — Title -->


### [2026-11-16] [BRAINSTORM] Scope and stack (shared gate with nuzul)
Owner picked 🟡 Balanced; chat UI React + TS. Key design choices: MongoDB per-conversation log + device cursors,
raw WebSocket protocol (not STOMP), Kafka→Redis node channels for fan-out, server-side envelope encryption (not E2E — conflicts with AI summary).

### [2026-11-30] [BRAINSTORM] — Sprint 0 scope and versions
- Start Hdra Sprint 0 now (owner overrides Nuzul 3.4 gate; scaffolding only, no conflict).
- Spring Boot 4.1.x + Modulith 2.1.x to match Nuzul (docs say Boot 3 → update docs).
- Scope 🟡: stories 0.1–0.3 now; 0.4 k3s WebSocket spike deferred to before Sprint 1 gateway (1.3).

### [2026-11-30] [BRAINSTORM] — 1.1 migration tool
- Owner picked 🟢 own small runner (ordered Migration beans, `migrations` collection, Mongo lock doc) over Mongock standalone (driver 4.x vs Boot 4's 5.x, unmaintained) and Liquibase-MongoDB (heavy).
- Docs to update: CLAUDE.md/architecture mention Mongock → "own migration runner (ADR-7)".

### [2026-11-30] [BRAINSTORM] — 1.2 conversations REST scope
- Owner picked 🟢: three endpoints only (create direct|group, list, PATCH members); members identified by Keycloak `sub`.
- User directory + `GET /users?q=` deferred to a new story 3.0 (before React start-a-chat flow). Unknown userIds are not rejected until then.
- Fixed in all options: direct create idempotent via directKey; creator = ADMIN; non-member → 404; last admin can't leave; DB validator errors mapped to clear 4xx.

### [2026-11-30] [BRAINSTORM] — 1.2 revised: owner picked 🟡
- Supersedes the 🟢 entry above. User directory in a new `users` Modulith module; messaging calls its named interface to validate memberIds.

### [2026-11-30] [BRAINSTORM] — 1.2 final: owner picked 🟢
- Supersedes the 🟡 revision. No `users` module in 1.2; story 3.0 (user directory + search) added at ship.

### [2026-12-01] [BRAINSTORM] — MinIO replacement: owner picked SeaweedFS (ADR-8)
- Options checked pullable today: SeaweedFS, Adobe S3Mock, Garage, RustFS, LocalStack. Picked SeaweedFS (Apache-2.0, one container, real presigned URLs).
- YAGNI: decision + docs now; container/Testcontainers wiring in story 4.1. Prod stays AWS S3 + CloudFront (6.2).

### [2026-12-02] [BRAINSTORM] — 1.3 gateway: owner picked 🟢
- Core: /ws TextWebSocketHandler, sealed Frame + Jackson, 5 s auth deadline, 16 KB cap, Bean Validation, JwtDecoder on first frame, close at token exp.
- Session registry in memory on this node. Redis route:{userId} + devices upsert deferred to 2.1 with their consumer (YAGNI). reauth/socket cap stay in 4.3.

### [2026-12-02] [BRAINSTORM] — 1.4 send: owner picked 🟡 + fail-fast master key
- AES-256-GCM body encryption with HDRA_MASTER_KEY (keyVersion 1) behind a BodyCipher port; 4.2 swaps in per-conversation envelope keys.
- Per-user in-memory token bucket on this node → `error RATE_LIMITED`; 4.3 makes it Redis-distributed.
- HDRA_MASTER_KEY unset → startup fails with a clear message; tests generate a key; k3s via Secret.

### [2026-12-02] [DECISION] — 1.4 spec-review scope confirmations (owner)
- Whitespace-only bodies rejected (INVALID); protocol doc says "1–4000 chars, not blank".
- Keep `error {clientMsgId, UNAVAILABLE}` on storage failure; socket stays open, client retries with the same clientMsgId.
- Keep conversationId as AES-GCM AAD (documented in database doc §3.4).

### [2026-12-06] [BRAINSTORM] — Story 1.5 history: join cutoff
- Options: 🟢 full history for every member · 🟡 cutoff by createdAt >= joinedAt (clock) · 🔴 cutoff by joinedSeq stored on the member.
- Chosen: 🔴 (owner). Exact cutoff by seq, no clock skew. Carries 🟡's unreadable-body handling (one tampered body → body null + unreadable, page still served).
- Consequence: data migration (backfill joinedSeq on existing members) + changeMembers must stamp joinedSeq atomically with the add.

### [2026-12-06] [BRAINSTORM] — Story 2.1 fan-out
- Q1 plaintext placement: A chosen (owner "ok" to recommendation) — Kafka and Redis carry ciphertext (bodyEnc, keyVersion); only the pushing node decrypts, plaintext lives in memory only.
- Q2 durability: 🟢 chosen — fire-and-forget KafkaTemplate.send after insert, failure logged, ack unaffected; gap repair covers loss (system design §failures). Rejected 🟡 Modulith outbox + DLT (new collection/dependency for pushes sync recovers anyway), 🔴 EOS/backpressure (YAGNI, 6.3 owns metrics).
- Also fixed: Redis channel `hdra:node:{id}` (pub/sub ignores DB index; Redis shared with Nuzul).

### [2026-12-06] [DECISION] — Story 2.1 Kafka publish extras (spec review finding 6)
- Owner approved: single publish worker + bounded queue 10k (drop + warn when full, sync repairs), producer max.block.ms 2000, topic auto-create at startup (hdra.kafka.partitions 6 / replicas 1, now in application.yml; prod replicas via Helm in 6.1). Spec review → PASS on that approval (reviewer round 2).

### [2026-12-06] [BRAINSTORM] — Story 2.2 receipts
- Chosen (owner "ok" to recommendation): 🟢 in-process Spring event ReceiptAdvanced (receipts → fanout @EventListener → LiveDelivery; Redis already crosses nodes) + recipients A = all members' online devices with joinedSeq < upToSeq, minus the reporting device. No NewMember add-on.
- Rejected: 🟡 Kafka hdra.chat.receipts (cursors already durable in Mongo, sync is source of truth) → update the system-design table; 🔴 coalescing / server read-by (YAGNI); recipients B (range query per receipt, stale group read-by).

### [2026-12-07] [DECISION] — Story 2.3 presence: option 🟢 A (pull presence, push typing)
- Online = the user has a live `route:{userId}` device (no separate presence key); `lastseen:{userId}` written on ping/auth and on close.
- GET /api/v1/conversations/{id}/presence for members only (404 otherwise); clients poll on open + every 30 s.
- typing {conversationId} → membership check → push to other members' online devices over node channels (no hdra:typing channel); 1 per 3 s per (user, conversation) per node; client hides after 5 s.
- Rejected: 🟡 B subscribe + push (dynamic per-user channels, needs keyspace notifications), 🔴 C push to all contacts (YAGNI).

### [2026-12-08] [BRAINSTORM] — Story 2.4 MembershipAuthzIT (release gate 6)
- Options: 🟢 A table-driven gate over today's member-only surfaces + send-vs-add race IT · 🟡 B = A + completeness check (every registered REST route and ClientFrame type must have an authz case or be listed public) · 🔴 C = B + PIT mutation testing.
- Chosen: 🟡 B (owner). Keeps "an authz test for each REST route and frame type" (security doc) enforced as 3.1 sync, 4.1 presign and the AI summary land.
- Rejected: C (new plugin, slower CI, redundant with hand mutations).

### [2026-12-08] [BRAINSTORM] — Story 3.1 sync
- Chosen: 🟡 B (owner) — per changed conversation: messages after cursor (≤200, hasMore), lastSeq, plus read state: my lastReadSeq and the other members' delivered/read cursors (ticks and multi-device unread repair on reconnect).
- Standing decisions (owner did not object): cursors for non-member/unknown/malformed ids ignored (reply identical to omitting them, gate 6); a conversation with no cursor starts at joinedSeq; caps 200/conversation and 1000/response with top-level hasMore.
- Rejected: 🟢 A messages only (ticks stale after reconnect); 🔴 C server-side DELIVERED + change tokens (hidden writes on a read path, YAGNI).

### [2026-12-08 19:00] [BRAINSTORM] — Story 3.2 client core: options presented (A oidc-client-ts + framework-free core, B A + one socket per browser via Web Locks, C keycloak-js + SharedWorker socket); awaiting pick
- [2026-12-08] User picked A: oidc-client-ts (PKCE, InMemoryWebStorage) + framework-free core (ChatSocket, OutboxQueue, MessageStore, SyncClient) on Dexie; Vite dev proxy for /api and /ws; 4401 → reconnect with fresh token, 4409 → stop and show "open in another tab"

### [2026-12-09 09:05] [BRAINSTORM] — Story 3.0 user directory: options presented (A upsert from token on every authenticated REST/WS entry + service-level member validation; B explicit PUT /users/me from the client; C Keycloak admin/event sync); awaiting pick
- [2026-12-09] User picked A (recommended): users module records {sub, name, email} from the token on REST entry (servlet filter after Spring Security) and on the WS auth frame, with an in-memory recently-recorded check; GET /api/v1/users?q= name-prefix search (2–64 chars, ≤20, id + name, never self, never email); ConversationService rejects unknown member ids via the users module API

### [2026-12-09] [BRAINSTORM] — Story 3.3 options presented
- A core chat (names in GET /conversations, conversations cache, list + unread + preview, messages + ticks, composer, offline banner, retry, DM picker, receipts) · B = A + group create, New-messages divider, day separators, presence dot + typing · C = B + virtualisation, Read-by panel, dark theme. Recommended A. Awaiting pick.
- [2026-12-10] User picked A ("a"): core chat UI.

### [2026-12-11 09:10] [DECISION] � 3.4 E2E placement
- Chosen: Balanced. Playwright in web/e2e, local npm run e2e + separate CI job (compose + 1 API replica + Vite), videos/traces on failure, non-blocking until stable.
- Rejected: local-only (no regression net); two-replica browser run (CrossNodeDeliveryIT already covers it, YAGNI).
- Also: add karim@hdra.local to the realm seed for the group scenario.


### [2026-12-11 12:40] [DECISION] � 4.1 media approach
- Chosen: Balanced. Presign PUT (mime+size signed, key media/{conversationId}/{id}), IMAGE send verifies prefix + HEAD, hdra.chat.media -> Thumbnailator consumer (real w/h, failed on undecodable), GET /media/{conversationId}/{id}?variant= -> membership check + 302 to a 10-min presigned GET. Web: attach + paste, client re-encode (<=2048px, strips EXIF), progress, thumb bubble. Two PRs (api, web).
- Rejected: no thumbnail consumer (drops story scope); live media-ready frame, offline image outbox, server re-encode (YAGNI).
- Env (local defaults approved): S3_ENDPOINT, S3_PUBLIC_ENDPOINT, S3_REGION=us-east-1, S3_BUCKET=hdra-media, S3_ACCESS_KEY=hdra, S3_SECRET_KEY=hdra-local-secret.


### [2026-12-13 10:05] [BRAINSTORM] — 4.2 options presented (green / yellow / red); awaiting owner pick

### [2026-12-13 10:15] [DECISION] — 4.2 approach: BALANCED
- Per-conversation DEK (AES-256) wrapped by master key (AES-GCM, AAD binds conversationId+version), stored in conversationKeys {conversationId, version, wrappedDataKey, kekId}; DEK versions ≥2 with rotate(); master-key rotation via HDRA_MASTER_KEY_PREVIOUS + rewrap pass (bodies never re-encrypted); v1 bodies stay readable. KMS, v1 backfill, admin endpoint: out of scope (YAGNI).
- HANDOFF: Security Engineer → Scrum Master. Context: approach picked. Need: batched plan. Constraints: BodyCipher seam unchanged for callers; no plaintext/keys in logs.

### [2026-12-13 14:20] [DECISION] — conversationKeys.conversationId stored as ObjectId
- Spec review of Batch 1 PASSed but flagged string vs ObjectId inconsistency with messages/conversations. Chose ObjectId (validator enforces type; no stray non-hex ids). Port keeps String hex; AAD binds the hex string.

### [2026-12-13 16:35] [BRAINSTORM] — 4.3 options presented (green/yellow/red); awaiting owner pick

### [2026-12-13 16:45] [DECISION] — 4.3 approach: BALANCED; Redis outage → fail-open to per-node buckets
- Owner picked 🟡; fail-open taken as recommended (terse approval rule). Bucket4j Lettuce proxy keyed hdra:rl:{scope}:{userId} with expiry; send 20 burst + 120/min; REST interceptor by route class → 429 + Retry-After ProblemDetail; 5 sockets/user via atomic Lua on route:{userId}, 4429 close; reconnecting device never refused. Out: per-IP, runtime-tunable limits, dashboards, k6.
- HANDOFF: Security Engineer → Scrum Master. Need: batched plan. Constraints: WS error frame unchanged (client already retries RATE_LIMITED); no new env vars.

### [2026-12-13 18:05] [DECISION] — Rate-limit config changes on live keys: explicit per-scope version (option A)
- Bucket4j 8.14 replaces a stored config only when the requested version is higher, so a hash of (burst, perMinute) would apply changes only by chance. Chose hdra.rate-limits.<scope>.version (default 1, bump with any change); higher version wins during rolling deploys. Rejected: hash (B), fingerprint in key (C: fresh burst for everyone).

### [2026-12-14 15:30] [DECISION] — 4.4 approach: BALANCED (deletion as a seq'd event)
- Owner picked 🟡. Sender-only within 1 h; original tombstoned (deletedAt, body + media fields wiped at delete time); a DELETE event {targetSeq} takes the next seq and rides send/fan-out/sync/gap repair so offline devices converge; lastMessage preview → "This message was deleted" when the target was latest; events not unread, hidden in history; media objects left to 5.3. Out: admin moderation delete, immediate S3 delete, audit log.
- HANDOFF: Tech Lead → Scrum Master. Need: batched plan. Constraints: no new env vars; seq gaps stay legal; REST route needs @RateLimited.

### [2026-12-14 17:10] [DECISION] — 4.4 deleted image bytes: delete S3 objects after commit (option A)
- Quality review M1: a deleted image's media stayed viewable via MediaViewService until 5.3. Owner picked A: after the delete commits, messaging raises an event and media deletes full + thumb objects best-effort; failures fall to the 5.3 orphan sweep. Rejected: B (view refuses unreferenced media), C (doc only).

### [2026-12-15 12:50] [DECISION] — 4.4 late-joiner DELETE events: option A (owner: "start")
- Batch 3 web client ignores DELETE events whose target it does not hold; Batch 4 documents the small leak (late joiner learns a pre-join message was deleted; seq gap already visible). Rejected B (server filters recipients/sync by joinedSeq < targetSeq: sync query + fan-out change, another review round).

### [2026-12-16 12:35] [DECISION] — Sprint 4 recording (rule 9): option A
- Add delete-for-everyone Playwright scenario; CI e2e uploads videos on every run; download into .recordings/s4-e2e-2026-12-16/. Rejected B (stop Nuzul stack), C (no delete coverage).

### [2026-12-17 09:15] [BRAINSTORM] — 5.1 feature flags approach
- Options: 🟢 server-side flags, managed with mongosh · 🟡 + platform-admin role, admin REST, Redis pub/sub cache invalidation · 🔴 + WS push, audit trail, admin UI
- Chosen: 🟡 Balanced (user). Rationale: delivers the admin role the PRD/security doc promise; 5.2 needs a clean rollout path. 🔴 is YAGNI for v1.

### [2026-12-18 09:15] [BRAINSTORM] — story 5.2 AI catch-up summary
- Chosen: 🟡 Balanced — backend (endpoint, AiSummaryPort on Spring AI ChatClient, opt-in toggle, flag gate, 10/day cap, circuit breaker + timeout, authz case) + web (flags fetch, opt-in toggle with disclosure, ">30 unread" pill, SummaryCard). Blocking request, fake port in IT/e2e.
- Rejected: 🟢 backend only (no demo); 🔴 streaming + cache + Ollama in CI (YAGNI).
- Provider: Ollama default locally (owner gave terse approval → recommended); AI_PROVIDER selects anthropic/openai/ollama.

### [2026-12-20 10:20] [BRAINSTORM] — story 5.3 cleanup jobs approach
- Options: 🟢 @Scheduled + Redis lock, no Batch · 🟡 Spring Batch, resourceless repository · 🔴 Spring Batch with MongoDB job repository.
- Picked: 🔴 (owner). Spring Batch 6.0.6 via spring-boot-starter-batch + MongoDefaultBatchConfiguration; BATCH_* collections by our migration runner (ADR-7).
- Hard delete removes tombstones only (deletedAt set); DELETE events stay for sync. Freed clientMsgId dedupe key after 30 days = accepted gap (owner gave no objection; recommended option taken).

### [2026-12-20 20:05] [BRAINSTORM] — story 6.1 approach
- Picked: 🟡 balanced (owner: "do the recommended"): chart + platform + Argo CD apps + offline checks, nginx web image, GHCR push + tag bump on main, graceful drain in the gateway, a separate Nuzul branch for shared-infra access.
- Mongo: plain StatefulSet, one-member replica set (not the operator); devops doc updated to match.
- Shared Redis stays passwordless for the demo: NetworkPolicy admits only Hdra API pods; recorded as an accepted gap in the security doc.
- Prod values: placeholders (hdra.example, issuer https://auth.nuzul.example/realms/hdra); secrets created by hand in the cluster, never handed to Claude.
- Nuzul changes on their own branch in a git worktree from Nuzul main, never touching Nuzul's uncommitted work.

### [2026-12-21 10:35] DECISION — 6.1 bring-up: pin tags by plain PR
- Options: 🟢 PR pinning both tags to the merge SHA / 🟡 + CI check that GHCR packages are public / 🔴 Argo CD Image Updater
- Chosen: 🟢 (owner). Package visibility checked by hand after the first push; owner makes them public if needed.

### [2026-12-21 12:00] DECISION — deploy Nuzul before Hdra (6.1 Batch 2 on hold)
- Options: A) Nuzul first deploy on mizan-node, then Hdra / B) only hdra ns + Secrets now / C) point Hdra at Mizan's platform
- Chosen: A (owner). Hdra Batch 2 waits for Nuzul's root to be synced and healthy and for real domains.

### [2026-12-21 12:20] DECISION — 6.2 approach: Balanced
- Options: 🟢 S3 + IAM + mongodump, no CloudFront / 🟡 + CloudFront OAC + trusted key group, app signs views when CDN_BASE_URL set / 🔴 + KMS, CRR, OIDC plan role, WAF
- Chosen: 🟡 (owner). Terraform tested offline (mock providers); apply is a later owner step.

### [2026-12-22 09:30] [BRAINSTORM] — story 6.3 approach
- Chosen: 🟡 Balanced. Nuzul pattern (starter, prometheus endpoint, Kafka observation, ServiceMonitor) + one trace per message WS send → Mongo → Kafka (context across publish worker) → fan-out → Redis pub/sub (traceparent in payload) → push; the 6 design metrics; dashboard JSON in the chart; Alloy/NetworkPolicy for hdra ns; IT asserting shared traceId across Kafka and cross-node.
- Rejected: 🟢 (trace breaks at worker thread, no design metrics); 🔴 (alerts, exemplars, local stack, tail sampling: YAGNI for now).

### [2026-12-23] [BRAINSTORM] — 6.4 k6 load test: SIMPLE
- Decision (owner): one API replica, 1:1 chats, one run at the target (2 k sockets, 1 k msg/s), short report.
- Not chosen: Balanced (two replicas, groups, ramp, CI smoke), Comprehensive (soak, replica kill, k3s).

### [2026-12-23] [BRAINSTORM] — 6.4 memory follow-up: BALANCED
- Decision (owner): heap histogram under load, smaller binary WebSocket buffer, explicit G1, 1.5 GiB limit (subject to the node's budget), then the full load again and an honest report.
- Not chosen: Simple (keep 768 Mi, publish the capacity that passes), Comprehensive (two replicas on the laptop).

### [2026-12-24 21:11] [BRAINSTORM] — throughput tuning (story 6.6): BALANCED
- Options: Simple (only the insert waits for the majority/journal), Balanced (+ recipients travel in MessageStored, fan-out without Mongo), Comprehensive (+ pool, Redis batching, cluster run).
- Chosen by the owner: Balanced, plan confirmed with it, incl. push and PRs for both branches once checks pass.
- Safety argument: one primary, one oplog; the insert's majority ack covers the earlier seq increment.

### [2026-12-25] DECISION — story 6.6 parked
- Options: A) park it, go to 6.5 / B) keep only recipients-in-event, restore the durable writes, measure again / C) look for the cause of the slow inserts
- Chosen: A (owner). perf/fanout-recipients (3eb3f0f) stays local: not verified, not pushed. Next: 6.5 (video, v1.0.0).

### [2026-12-25] DECISION — story 6.5: Balanced
- Options: Simple (record existing flows, tag) / Balanced (+ two API replicas in CI e2e, recorded cross-node test, known gaps in the release notes) / Comprehensive (deploy Nuzul + Hdra on k3s first, film there)
- Chosen by the owner: Balanced, with the plan: push, PR (owner merges), then tag v1.0.0 and GitHub release with the demo video once main is green.

### [2026-12-26] DECISION — groups in the web app: Balanced
- Options: Simple (web only) / Balanced (+ make admin, live member changes) / Comprehensive (+ rename, read-by, chat lines)
- Chosen: Balanced (owner).
