# Test Strategy: Hdra

Owner: Test Architect · Status: DRAFT

## Pyramid
| Layer | Tool | Scope |
|---|---|---|
| Unit | JUnit 5 | Frame parsing/validation, the receipt `$max` logic, encryption round trip, rate-limit config |
| Architecture | Spring Modulith verify + ArchUnit | Module boundaries |
| Integration | Testcontainers (Mongo replica set, Redis, Kafka) | Seq, dedupe, sync, fan-out, receipts, integrity |
| WebSocket | Java `StandardWebSocketClient` against a random-port app; Awaitility | Protocol, auth deadline, authz per frame |
| Multi-node | **Two Spring contexts in one test JVM** sharing the containers, each with its own `nodeId` | Cross-node delivery |
| Frontend | Vitest + fake-indexeddb; a fake WebSocket and fake timers for `ChatSocket` (fake-indexeddb needs real timers, so IndexedDB tests use short real delays) | OutboxQueue, gap detection, reconnect backoff |
| E2E | Playwright with **two browser contexts** (two users) + a third (second device) | Send/receive, ticks, offline → online, group read-by. Story 6.5: `cross-node.e2e.ts`, one user's socket on each of two API replicas. Story 7.1: `groups.e2e.ts`, groups made and managed in the app, changes seen live on the other replica |
| Load | k6 WebSocket | 2 k sockets, 1 k msg/s, delivery-latency p99. Story 6.4: not met yet, see `load-test-hdra.md` |

## Release-gate tests (must exist before the sprint that ships the feature closes)
1. `SeqOrderingIT`: 50 concurrent senders × 20 messages in one conversation give 1000 unique seqs and history strictly ordered.
2. `DedupeIT`: the same `clientMsgId` sent 5× (sequential and parallel) gives 1 stored message and 5 identical acks.
3. `CrossNodeDeliveryIT`: A on node 1, B on node 2; B receives within 1 s; also B's second device on node 1.
4. `OfflineSyncIT`: B offline, 30 messages sent; reconnect with cursors gives exactly 30, in order, with nothing duplicated.
5. `GapRepairTest` (web): receiving seq 7 after 5 triggers `sync` for that conversation exactly once.
6. `MembershipAuthzIT`: a non-member is refused on send, history, sync, presign and summary. An outsider, a removed member, an unknown id and a malformed id all get the same answer, and nothing changes. A completeness check fails on any controller route or frame type with no case that is not listed public, so sync (3.1), presign (4.1) and summary add their case when they land. `MemberJoinRaceIT` adds the join race: a member added during sends sees exactly what came after the join, in history and live.

## Coverage
JaCoCo ≥ 80 % (CTS rule 6) on `api`; Vitest coverage ≥ 70 % on `web/src/lib`; Sonar gate as in Nuzul.
