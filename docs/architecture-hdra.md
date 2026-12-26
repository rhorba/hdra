# Architecture: Hdra

Owner: Software Architect · Status: DRAFT

## 1. Overview
A monorepo: `api/` (Spring Boot 4, Java 21, Maven wrapper), `web/` (React 19 + TypeScript + Vite), `deploy/helm/hdra`, `infra/terraform/aws`.
The runtime picture is in `system-design-hdra.md`, Step 3.

## 2. Architecture decision records
### ADR-1: Modular monolith (Spring Modulith), horizontally scaled
Modules: `gateway`, `messaging`, `fanout`, `receipts`, `presence`, `users`, `media`, `ai`, `jobs`, `shared`. `users` (story 3.0) owns the directory; `messaging` asks it which ids are unknown, `gateway` records callers on auth. Every pod runs all of them.
Cross-node behaviour is real from day one (≥ 2 replicas locally via compose `scale`), so the design cannot quietly depend on a single node.

### ADR-2: Raw Spring WebSocket (`TextWebSocketHandler`) with a typed JSON frame protocol, not STOMP
STOMP's in-memory broker does not span nodes, and its broker relay would need RabbitMQ. A small typed protocol (sealed interface `Frame`
+ Jackson polymorphism) is easier to test and to explain. Virtual threads (Java 21) handle the blocking Mongo calls per frame.
Kafka consumers are the exception: they run on platform threads, because consumers closing together on Java 21 virtual threads can deadlock the JVM
(`KafkaListenerThreadsConfig`).

### ADR-3: Spring Data MongoDB with `MongoTemplate` for the atomic operations
Repositories for simple CRUD. `findAndModify` for the seq increment, and `$max` updates for receipts, are written explicitly.

### ADR-4: Kafka keyed by conversationId; Redis pub/sub channel per node
Kafka gives durable, ordered-per-conversation fan-out input; Redis `hdra:node:{id}` channels give the last hop to the socket.
Consumers are idempotent (they push frames, and the client dedupes by seq).
Story 2.1: Kafka and Redis are shared with Nuzul in prod, and Redis pub/sub ignores the DB index, so every topic and channel carries the
`hdra.`/`hdra:` prefix. Neither carries plaintext: events hold the ciphertext (`bodyEnc`, `keyVersion`) and only the node that pushes to
the socket decrypts, in memory. Publishing is fire-and-forget after the ack; a lost publish costs only the live push, which sync repairs.
Module calls: `messaging` publishes `MessageStored` · `fanout` consumes it, asks `messaging` for members and calls `gateway`'s
`LiveDelivery` · `gateway` owns sockets, the `route:{userId}` table and the node channels.
Receipts (story 2.2): `gateway` → `receipts.ReceiptRecorder` → `messaging.ReadCursors` (`$max`); a moved cursor becomes the in-process
event `ReceiptAdvanced`, which `fanout` turns into a `LiveDelivery` push. The event breaks what would be a `gateway` → `receipts` →
`gateway` cycle.
Group changes (story 7.1): `messaging` publishes the in-process event `ConversationChanged` once the change is stored; `fanout` turns it
into a `LiveDelivery` push of the id alone, off the request's thread, so Redis being down never fails the change. No Kafka topic, as for receipts.
Presence (story 2.3): `presence`'s endpoint asks `messaging.ConversationMembers.membersOf` for the members and `gateway.PresenceLookup`
for their state; the gateway owns the Redis route table that online and last seen come from. Typing stays inside `gateway` (frame →
throttle → members → node channels).

### ADR-5: Client architecture (React)
- `ChatSocket`: a reconnecting WebSocket (backoff + jitter) that runs auth on the first frame and the ping/pong heartbeat.
  Story 3.2: equal jitter from 1 s up to 30 s; a socket silent for 60 s is dropped; close 4401 reconnects with a fresh
  token; 4409 (another tab took this device's socket) stops it and the UI says so.
- `OutboxQueue` in IndexedDB (Dexie) holds pending sends with `clientMsgId`, retried until acked. It survives tab reloads.
  Story 3.2: resent oldest first on every authenticated connect; `UNAVAILABLE` and `RATE_LIMITED` retry with the same
  id, any other error marks the message failed.
- `MessageStore` in IndexedDB holds per-conversation messages by seq, cursors, and gap detection that triggers `sync`.
  Story 3.2: one Dexie database per user. A conversation's cursor is the highest seq held with nothing missing below
  it. A message above cursor + 1 starts a sync from all cursors; one sync runs at a time, and gaps seen meanwhile get at
  most one follow-up, only if the first did not fill them. Everything sync returns up to its last message is all the
  server has, so a seq still missing there is a legal gap and the cursor moves past it. Sync also runs on every connect
  and every 60 s.
- Auth (story 3.2): oidc-client-ts, code flow + PKCE, tokens in an in-memory store. Renewal is on demand and single-flight
  (Keycloak rotates refresh tokens, so two renewals at once would spend a used one). In dev, Vite proxies `/api` and
  `/ws`, so the API needs no CORS.
- TanStack Query for REST; Zustand for UI state; Tailwind CSS. No Redux (YAGNI).

Story 3.3 screens (`web/src/chat`) read IndexedDB through Dexie live queries, so a live message, ack, receipt or sync
reaches the screen without extra wiring. The client keeps a `conversations` table (GET /conversations, refreshed on connect and when a message
arrives for an unknown conversation) and a `ReceiptSender` that reports DELIVERED and READ up to the store's gap-free cursor, rising only and
coalesced (300 ms); READ is sent only while a conversation is open and the tab is visible.

### ADR-6: Spring AI behind an `AiSummaryPort`
The provider is chosen by configuration (Anthropic, OpenAI or Ollama). The prompt receives only the last ≤ 200 unread messages, decrypted in memory, and nothing is stored.
Built in story 5.2: `AI_PROVIDER` sets `spring.ai.model.chat` (Spring AI 2.1.1; every other model type `none`); `echo` is an offline port for tests and the CI e2e; anthropic/openai refuse to start with a blank `AI_API_KEY`. `ma.hdra.ai` reads conversation data only through the public `ma.hdra.messaging.CatchUp` port, which applies membership, the group opt-in and the join boundary and returns the decrypted window; the ai module adds the flag, the daily quota (Redis), the breaker and the prompt.

### Cleanup jobs (story 5.3)
`ma.hdra.jobs` runs two Spring Batch 6 jobs with the job repository in MongoDB (`MongoDefaultBatchConfiguration`, own `MongoTemplate` and `MongoTransactionManager`, no JDBC). It touches data only through public ports: `messaging.DeletedMessages` and `messaging.MediaReferences`, and `media.MediaInventory`, which owns the key layout and refuses to delete outside it. Boot never launches jobs at startup (`spring.batch.job.enabled=false`); `CleanupScheduler` starts them on a cron where `hdra.jobs.enabled`.

### ADR-7: Own MongoDB migration runner, not Mongock
Mongock's last release (5.5.1, March 2025) has no Spring Data 5 / Boot 4 driver. `shared.migration` holds a small runner instead:
modules declare `Migration` beans (`id` + `apply(MongoTemplate)`); at startup they run once each in id order, recorded in
`migrations`. A lock document in `migrationLock` (5-minute expiry, taken over if its holder died) lets one replica migrate
while the others wait. A failure stops startup and is retried on the next start. Shipped migrations are never edited.
`shared.flags` (story 5.1) owns `featureFlags` (M011) and exposes only `FeatureFlags` (`isOn`, `enabledFor`) and the `FeatureFlag` record as the `flags` named interface; its controller (user and admin routes) stays package-private.

### ADR-8: SeaweedFS as the local S3-compatible store
MinIO no longer publishes container images (pulls failed in Sprint 0). Local and test media storage uses SeaweedFS
(`chrislusf/seaweedfs`, Apache-2.0, `weed server -s3`): one container for compose and Testcontainers, real S3 API with
presigned PUT/GET checked server-side. Considered: Adobe S3Mock (test-only, partial signature checks), Garage (AGPL,
needs a cluster layout step), RustFS (young, breaking changes), LocalStack (heavy, account token). Production stays on
AWS S3 + CloudFront (story 6.2); the app only talks the S3 API, so the store is a config change. Wired in story 4.1.

## 3. Package layout
```
ma.hdra.{gateway,messaging,fanout,receipts,presence,users,media,ai,jobs,shared}.{domain,application,adapter}
```

## 4. Infrastructure
Local `compose.yaml`: MongoDB (single-node replica set), Redis, Kafka (KRaft), Keycloak (realm `hdra`), S3-compatible store SeaweedFS (ADR-8, from Sprint 4), Mailpit (not needed), Ollama (optional profile).
Prod: k3s via Helm; Mongo via the MongoDB Community Operator; Redis, Kafka and Keycloak shared with Nuzul in separate namespaces/realms.
