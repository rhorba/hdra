# Architecture: Hdra

Owner: Software Architect · Status: DRAFT

## 1. Overview
A monorepo: `api/` (Spring Boot 4, Java 21, Maven wrapper), `web/` (React 19 + TypeScript + Vite), `deploy/helm/hdra`, `infra/terraform/aws`.
The runtime picture is in `system-design-hdra.md`, Step 3.

## 2. Architecture decision records
### ADR-1: Modular monolith (Spring Modulith), horizontally scaled
Modules: `gateway`, `messaging`, `fanout`, `receipts`, `presence`, `media`, `ai`, `jobs`, `shared`. Every pod runs all of them.
Cross-node behaviour is real from day one (≥ 2 replicas locally via compose `scale`), so the design cannot quietly depend on a single node.

### ADR-2: Raw Spring WebSocket (`TextWebSocketHandler`) with a typed JSON frame protocol, not STOMP
STOMP's in-memory broker does not span nodes, and its broker relay would need RabbitMQ. A small typed protocol (sealed interface `Frame`
+ Jackson polymorphism) is easier to test and to explain. Virtual threads (Java 21) handle the blocking Mongo calls per frame.

### ADR-3: Spring Data MongoDB with `MongoTemplate` for the atomic operations
Repositories for simple CRUD. `findAndModify` for the seq increment, and `$max` updates for receipts, are written explicitly.

### ADR-4: Kafka keyed by conversationId; Redis pub/sub channel per node
Kafka gives durable, ordered-per-conversation fan-out input; Redis `node:{id}` channels give the last hop to the socket.
Consumers are idempotent (they push frames, and the client dedupes by seq).

### ADR-5: Client architecture (React)
- `ChatSocket`: a reconnecting WebSocket (backoff + jitter) that runs auth on the first frame and the ping/pong heartbeat.
- `OutboxQueue` in IndexedDB (Dexie) holds pending sends with `clientMsgId`, retried until acked. It survives tab reloads.
- `MessageStore` in IndexedDB holds per-conversation messages by seq, cursors, and gap detection that triggers `sync`.
- TanStack Query for REST; Zustand for UI state; Tailwind CSS. No Redux (YAGNI).

### ADR-6: Spring AI behind an `AiSummaryPort`
The provider is chosen by configuration (Anthropic, OpenAI or Ollama). The prompt receives only the last ≤ 200 unread messages, decrypted in memory, and nothing is stored.

### ADR-7: Own MongoDB migration runner, not Mongock
Mongock's last release (5.5.1, March 2025) has no Spring Data 5 / Boot 4 driver. `shared.migration` holds a small runner instead:
modules declare `Migration` beans (`id` + `apply(MongoTemplate)`); at startup they run once each in id order, recorded in
`migrations`. A lock document in `migrationLock` (5-minute expiry, taken over if its holder died) lets one replica migrate
while the others wait. A failure stops startup and is retried on the next start. Shipped migrations are never edited.

## 3. Package layout
```
ma.hdra.{gateway,messaging,fanout,receipts,presence,media,ai,jobs,shared}.{domain,application,adapter}
```

## 4. Infrastructure
Local `compose.yaml`: MongoDB (single-node replica set), Redis, Kafka (KRaft), Keycloak (realm `hdra`), S3-compatible store (Sprint 4: MinIO no longer publishes images; replacement TBD), Mailpit (not needed), Ollama (optional profile).
Prod: k3s via Helm; Mongo via the MongoDB Community Operator; Redis, Kafka and Keycloak shared with Nuzul in separate namespaces/realms.
