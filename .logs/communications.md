# Communications Log
<!-- Tracks key questions, user preferences, handoffs -->
<!-- Format: ### [YYYY-MM-DD HH:MM] PREFERENCE/HANDOFF/QUESTION — Title -->


### [2026-11-30] [UNDERSTAND] — Sprint 0 kickoff ("lets cook")
- Track: Full (new codebase, multi-specialist). Env vars: Sprint 0 uses local compose defaults only.
- Open: Nuzul gate (3.4 not shipped), Spring Boot 3 vs 4 (Nuzul is on 4.1.2), Sprint 0 scope.

### [2026-11-30] [UNDERSTAND] — Story 1.1 Mongo migrations (validators + indexes + integrity tests)
- Track: Standard (data migration → never Quick; docs already exist). Branch feature/1.1-mongo-migrations from merged main.
- Scope: $jsonSchema validators (messages, conversations), 6 indexes (database doc §2), integrity ITs (§4). No new env vars.
- Finding: Mongock dormant (last release 5.5.1, 2025-03), no Spring Data 5 / Boot 4 driver → approach decision needed.

### [2026-11-30] [UNDERSTAND] — Story 1.2 REST: conversations + members
- Track: Standard (API + authz + schema, multi-specialist). No new env vars.
- Scope (system design §REST): POST /conversations (direct|group), GET /conversations, PATCH /conversations/{id}/members.
- Authz (security §4): membership + group ADMIN for member management. Users = Keycloak `sub`.
- Gap found: UX flow 1 "search users by name" needs a user directory; no story owns it.

### [2026-12-01] [UNDERSTAND] — Story 0.4 spike: WebSocket through Traefik on k3s
- Track: Standard (infra on shared prod cluster). Goal: 1 WS held 10 min with 25 s pings, zero drops, through Traefik (+ OCI LB).
- Owner picked the machine: OCI k3s (real prod path). No kubectl context for it on this laptop yet (contexts: docker-desktop, kind-devops-demo, minikube).
- Needed from owner: cluster access (kubeconfig) and the public entry point (LB IP or domain).

### [2026-12-02] [UNDERSTAND] — Story 1.3 WebSocket gateway
- Track: Standard (auth on the socket + new module code). Branch feature/1.3-ws-gateway off main; 0e5640b cherry-picked.
- Scope (system design §protocol, security §2-4): /ws, first-frame `auth {accessToken, deviceId}` within 5 s, ping/pong 25 s, max frame 16 KB, Bean Validation per frame, sealed `Frame` + Jackson (ADR-2).
- Out of scope by story map: send (1.4), Redis fan-out consumers (2.1), presence (2.3), Bucket4j + 5-socket cap (4.3). No new env vars.

### [2026-12-02] [UNDERSTAND] — Story 1.4 send
- Track: Standard (authz-bearing write path, binding DB rules, cross-module). Branch feature/1.4-send cut from feature/1.3-ws-gateway head (PR #6 open; includes the 1.3 log commit).
- Scope: `send {clientMsgId, conversationId, type, body}` → rate limit → findOneAndUpdate $inc lastSeq with membership → insert (MAJORITY) → `ack {clientMsgId, seq, serverTs}` / `error {clientMsgId, code}`. Release gates SeqOrderingIT, DedupeIT.
- Binding: senderId from the socket; ack only after insert; dedupe returns the original ack (look up before $inc to avoid a gap per retry); bodies encrypted at rest (DB rule 4).
- Tension: envelope encryption is 4.2 and Bucket4j is 4.3, but rule 4 forbids plaintext now and the story names a rate limit → brainstorm.
- Env: HDRA_MASTER_KEY needed now (already in .env.example, empty). Gateway → messaging needs a public API in the messaging base package (Modulith).

### [2026-12-06] [UNDERSTAND] — Story 1.5 history endpoint
- Track: Standard (authz-bearing read path, decrypt, release gate MembershipAuthzIT touches it). PR #7 merged; branch feature/1.5-history off origin/main, a51d46b cherry-picked.
- Scope (system design §REST, DB index {conversationId:1, seq:-1}): `GET /api/v1/conversations/{id}/messages?beforeSeq&limit` → membership check (security doc §1) → seq-desc page → `BodyCipher.open`.
- Binding: seq gaps legal (never assume contiguity); non-member treated like ConversationService (404, no existence leak); body plaintext only in the response, never logged.
- Open decisions → brainstorm: membership check shape, join cutoff (do new group members see older history?), page shape/order, tampered-body behaviour.
- Env: none new.

### [2026-12-06] [UNDERSTAND] — Story 2.1 Kafka fan-out + Redis node channels
- Track: Standard (cross-module, new infra paths, plaintext-handling rule, release gate CrossNodeDeliveryIT). PR #8 merged; branch feature/2.1-fanout off origin/main, b4565c6 cherry-picked.
- Scope (system design §flow steps 3–4, ADR-4): after ack publish to `chat.messages` keyed by conversationId → fanout consumer (group) loads members → Redis `route:{userId}` (deviceId → nodeId, TTL 60 s, refreshed on ping) → PUBLISH node:{nodeId} → owning node pushes S→C `msg` frame. Sender's sending device excluded (it has the ack); sender's other devices included.
- Gate: CrossNodeDeliveryIT — A on node 1, B on node 2, B receives within 1 s; also B's second device on node 1 (two Spring contexts, shared containers).
- Tensions → brainstorm: plaintext must never be written (Kafka is a durable log → no plaintext in it); publish durability after ack (doc tolerates loss via gap repair); Redis shared with Nuzul in prod and pub/sub ignores DB index → channel names need an `hdra:` prefix.
- Out of scope: receipts (2.2), presence/typing (2.3), MembershipAuthzIT (2.4), sync (3.1), OTel headers (6.3).
- Env: none new (REDIS_URL, KAFKA_BOOTSTRAP, HDRA_NODE_ID already in .env.example).

### [2026-12-06] [UNDERSTAND] — Story 2.2 receipts
- Track: Standard (authz on a write path, cross-module, DB rule §3.3). PR #9 merged; branch feature/2.2-receipts off origin/main, 2b8bdc0 cherry-picked.
- Scope (system design §protocol, database §3.3, ux flows 2/4/6): C→S `receipt {conversationId, upToSeq, kind: DELIVERED|READ}` → `$max` on the caller's member cursor (lastDeliveredSeq / lastReadSeq; READ implies DELIVERED), membership in the same filter → S→C `receipt {conversationId, userId, upToSeq, kind}` to the other devices that need it (sender ✓✓ / blue ✓✓, group "read by N", same read state on a second device).
- Found: a client could send upToSeq > lastSeq and pre-mark future messages read → clamp in the atomic update. A cycle gateway → receipts → gateway (LiveDelivery) would fail Modulith verify → needs an event hop.
- Out of scope: sync returning cursors (3.1), unread counts in the list, presence (2.3), MembershipAuthzIT (2.4). Backlog candidate that fits: NewMember type (receipts touch members).
- Env: none new.

### [2026-12-08 19:00] [UNDERSTAND] — Story 3.2 React client core
- Scope: auth (Keycloak PKCE, tokens in memory), ChatSocket, MessageStore, OutboxQueue (Dexie), gap repair + GapRepairTest (release gate 5)
- Track: Standard (auth touched; ADR-5 already fixes the shape). Lead: frontend-dev; security-engineer for auth; tester for gate 5
- Findings: server has no `reauth` frame (expiry = close 4401 → reconnect with fresh token); REST has no CORS (only /ws origins); 3.0 user directory not built (needed by 3.3, not 3.2); Dexie/fake-indexeddb not installed
- Env (web, local defaults known, no secrets): VITE_OIDC_AUTHORITY, VITE_OIDC_CLIENT_ID, VITE_API_URL, VITE_WS_URL

### [2026-12-09 09:00] [UNDERSTAND] — Story 3.0 user directory
- Scope (stories doc): store id/name/email from the token on sign-in; GET /users?q= prefix search returning id + name; reject unknown member ids in conversation create/PATCH (deferred from 1.2; UX flow 1 "Start a chat")
- Track: Standard (new Modulith module + collection/migration + validation change on an authz-sensitive path). Lead: backend-dev; DBA (collection, index), security-engineer (enumeration, PII), test impact: 17 test files create conversations with ad-hoc user ids
- Env: none new (claims come from the existing Keycloak token: sub, name/preferred_username, email)
- Note: seed users exist in Keycloak but only enter the directory on first sign-in

### [2026-12-09] [UNDERSTAND] — Story 3.3 chat UI
- User merged PR #15 ("merged"); 3.3 starts on feature/3.3-chat-ui (log commit cherry-picked).
- Track: Standard (frontend + UX/UI + a small API change). No new env vars.
- Gaps found: web client sends no receipts; no conversation metadata on the client; no way to turn user ids into names (directory is prefix search only).

### [2026-12-12 10:00] [UNDERSTAND] — 4.1 PR 2 (web media)
- Owner: "lets cook" = continue from last SESSION_END. Track: Standard (frontend + tester; contract already shipped in PR #18).
- Contract: POST /api/v1/media/presign {conversationId,mime,size} -> {mediaId,uploadUrl,method,headers,expiresAt}; send frame messageType IMAGE + mediaId,w,h (no body); msg frame/sync carry media {id,mime,size,w,h}; GET /api/v1/media/{cid}/{mid}?variant= -> {url,expiresAt}.
- Env: none new for web (Vite proxy already covers /api; uploads go to S3_PUBLIC_ENDPOINT URL from presign).
- BRAINSTORM: decided 2026-12-11 (Balanced, decisions.md) — web half reused, no new options.

### [2026-12-13 10:00] [UNDERSTAND] — Story 4.2 envelope encryption
- Track: Standard (one story, but security + new collection/migration → never Quick; Security Engineer leads, DBA + Backend engaged).
- Seam: BodyCipher (seal/open, keyVersion) used by Send/History/Sync/MessageBodies; AesGcmBodyCipher = v1 under HDRA_MASTER_KEY. DB doc §3.4: v≥2 = per-conversation data keys, v1 stays readable.

### [2026-12-13 16:30] [UNDERSTAND] — Story 4.3 Bucket4j limits + socket caps
- Track: Standard (security/DoS controls, gateway + REST, Redis). Security Engineer leads; Backend + DevOps engaged.
- Exists: SendRateLimiter (per-node Bucket4j, burst 20, refill 1/200ms), 16 KB frame cap, 5 s auth deadline, route:{userId} Redis hash (deviceId→nodeId, per-field TTL). Missing vs docs: global (Redis) buckets, 120/min sustained, 5 sockets/user, per-user REST limits (security doc: directory search deferred to 4.3). Summary 10/day belongs to 5.2.
- Env vars: none new (REDIS_URL exists); limits in application.yml.

### [2026-12-14 15:20] [UNDERSTAND] — 4.4 Soft delete for everyone
- Feature, existing codebase, medium. Track: Standard (API + WS protocol + web + data). Spec source: system design `DELETE /messages/{id}` (sender only, within 1 h), messages.deletedAt + partial index exist, 5.3 job hard-deletes after 30 days. No new env vars.

### [2026-12-17 09:05] [UNDERSTAND] — 5.1 feature flags
- Scope: `featureFlags { _id: name, enabled, percent, allowUsers[] }` (system design §data), percentage rollout by hash of userId; gates the 5.2 AI summary and new protocol frames.
- Gaps found: no platform-admin role in Keycloak realm or SecurityConfig yet (PRD §2 / security §27 promise one); `shared` has no flags package; next migration id is M011.
- Track: Standard — touches auth (admin role) + a new collection/migration. Env vars: none new expected.

### [2026-12-18 09:05] [UNDERSTAND] — story 5.2 AI catch-up summary
- Scope (stories S5, system design §1.7, ADR-6, UX journey 5, security §2/§4): POST /api/v1/conversations/{id}/summary for groups, flag-gated (5.1), opt-in per group (summaryEnabled), ≤200 unread messages decrypted in memory, nothing stored, 10/day/user cap, circuit breaker → "summary unavailable", MembershipAuthzIT case, prompt-injection framing.
- Track: Standard — feature across api + web, touches authz and data leaving the server; docs and ADR-6 already exist, so no new document chain.
- Env: AI_PROVIDER / AI_API_KEY / AI_MODEL already in .env.example; values asked of owner.

### [2026-12-20 10:05] [UNDERSTAND] — story 5.3 cleanup jobs
- Track: Standard (data deletion in Mongo and the object store; never Quick).
- Scope (system design §Sharding and cleanup): nightly hard-delete of soft-deleted messages after 30 days; remove media objects with no message after 24 h, full images and `{key}-thumb` (security §8 known gap).
- Facts: `jobs` module is empty; `messages {deletedAt:1}` partial index exists; no `media.key` index; MediaStore has no list; no @Scheduled anywhere yet; Spring Batch artifacts in local m2. Env vars: none new expected (retention/cron as hdra.jobs.* properties with defaults).
- Specialists: backend-dev (lead), DBA (index + delete semantics), security (§8), devops (lifecycle rule, multi-pod lock).

### [2026-12-20 19:55] [UNDERSTAND] — story 6.1 Helm chart, shared-infra values, Argo CD app
- Track: Standard (deploy work; never Quick). Branch feature/6.1-helm-chart off chore/s5-recording.
- Today: no chart, no web image (no Dockerfile/nginx), no image push to GHCR (CI builds the API tarball for Trivy only), no preStop/drain or reconnect frame in the gateway (devops doc + system design promise both). Mongo prod = devops doc's Community Operator, 1-member RS.
- Shared infra exists only as Nuzul manifests (nothing applied to a cluster yet): nuzul-redis (no password; NetworkPolicy admits only Nuzul API pods), Strimzi Kafka `nuzul` plain 9092 (no auth/TLS), Keycloak `nuzul-keycloak` at auth.nuzul.example. Sharing needs changes in the Nuzul repo (NetworkPolicies, hdra realm import). Nuzul has uncommitted work in progress: do not edit it without the owner.
- Pattern to follow: ../nuzul/deploy (helm/, platform/, argocd/ app of apps, validate.sh, CI job deploy with helm lint + kubeconform + Trivy config).
- Env vars for prod (rule 10): domain(s), OIDC issuer, AI provider/key, AWS keys (6.2), master key: secrets created by hand in the cluster, never given to Claude.

### [2026-12-22 09:20] [UNDERSTAND] — story 6.3 OTel traces through Kafka + Grafana dashboard
- Track: Standard (API + chart + dashboards; DevOps + Backend; no auth/data migration). Owner said "lets cook" = continue.
- Found: Hdra has actuator only, no tracing, no prometheus endpoint, none of the 6 design metrics (system design §Observability). Nuzul 6.3 already runs Tempo + Loki + Alloy (OTLP :4318) + Grafana sidecar dashboards in ns monitoring, and has the Boot 4 pattern (spring-boot-starter-opentelemetry, OTLP off unless endpoint env set, template observation for traceparent).
- Hdra gaps: KafkaMessagePublisher hands off to a worker thread (context lost); last hop is Redis pub/sub node:{id} (no headers); raw WebSocket frames have no observation.
- Env vars: MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT (chart value, unset locally). No secrets.
