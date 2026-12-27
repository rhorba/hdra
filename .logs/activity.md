# Activity Log
<!-- Tracks completed tasks, milestones, and deliverables -->
<!-- Format: ### [YYYY-MM-DD HH:MM] COMPLETED/MILESTONE — Title -->


### [2026-11-16] [PLAN] Foundation docs drafted (10 files), committed and pushed (CTS rule 13).

### [2026-11-30] [PLAN] — Sprint 0 (0.1–0.3) in 4 batches, awaiting confirmation
- B1 api skeleton (Boot 4.1.2/Modulith 2.1.1, ModularityTest, Testcontainers IT, JaCoCo, Spotless)
- B2 web skeleton (React 19/Vite/TS/Tailwind, Vitest) · B3 compose stack + app scale=2 · B4 CI + README + docs Boot4 touch-up
- Branch: feature/sprint-0-foundation
- [2026-11-30] Plan confirmed by owner (images built+scanned, not pushed, until Sprint 6). EXECUTE B1 started.

### [2026-11-30] [EXECUTE] — Sprint 0 B1 api skeleton (story 0.1a)
- api/: Boot 4.1.2, Modulith 2.1.1, virtual threads, 9 module packages, SecurityConfig (JWT RS, health public)
- Tests: ModularityTest (2) + HdraApiApplicationIT on Testcontainers Mongo RS/Redis/Kafka (2) — `./mvnw verify` BUILD SUCCESS, JaCoCo gate met
- Note: Docker Desktop was stopped; started it before IT run.

### [2026-11-30] [EXECUTE] — Sprint 0 B2 web skeleton (story 0.1b)
- web/: Vite 8 + React 19 + TS strict + Tailwind v4 (ui-hdra tokens, OS dark mode), oxlint (template default, replaces ESLint) + Prettier, Vitest + RTL
- lint ✅ · test 1/1 ✅ coverage 100% (threshold 80) · build ✅ (219 kB JS)

### [2026-11-30] [EXECUTE] — Sprint 0 B3 local stack (story 0.2)
- compose.yaml: mongo:7.0 single-node RS (self-initiating healthcheck), redis, kafka KRaft (INTERNAL/EXTERNAL listeners), keycloak 26.8.2 + realm-hdra.json (hdra-web PKCE, hdra-api audience, 2 test users)
- app profile: Jib image hdra-api:local, `--scale app=2` → both replicas UP, 401 without token, distinct node ids (hostname fallback)
- Host ports offset from Nuzul (redis 6380, kafka 9094, keycloak 8181); app uses random host ports (port ranges race under --scale)
- MinIO dropped: images no longer published (Docker Hub/quay denied) → replacement decision deferred to Sprint 4

### [2026-11-30] [EXECUTE] — Sprint 0 B4 CI + README + docs (story 0.3)
- .github/workflows/ci.yml: api verify (JaCoCo 80%) + SonarCloud (skipped w/o SONAR_TOKEN), web lint/test:coverage/build, Trivy fs (vuln+secret), api Jib image → Trivy (no push until Sprint 6)
- README: stack, mermaid architecture, five-step summary, local run, tests. Docs: Boot 3 → Boot 4; architecture notes MinIO gap.
- Secret scanning via Trivy's secret scanner instead of a separate gitleaks job (one tool).

### [2026-11-30 21:00] [SHIP] — Sprint 0 foundation (stories 0.1–0.3)
- Summary: feature/sprint-0-foundation @ 7c9e8d0 pushed; PR #1 → main (https://github.com/rhorba/hdra/pull/1)
- CI: run 46499405143 red (mvnw not executable) → fixed → run 46499660809 green (api, web, security, images)
- Video recording: n/a — Sprint 0 has no user-facing flows (rule 9 applies from Sprint 3)
- Status: complete
### [2026-11-30] [PLAN] — Story 1.1 in 2 batches, awaiting confirmation
- B1 shared.migration runner + lock + MigrationRunnerIT · B2 M001–M004 validators/indexes + SchemaIntegrityIT
- `$max` cursor test moved to 2.2 (receipts code owns the rule)

### [2026-11-30] [EXECUTE] — 1.1 B1 migration runner (ADR-7)
- shared.migration (named interface): Migration, MigrationRunner (ApplicationRunner, id order, `migrations` record, `migrationLock` doc w/ 5 min TTL + takeover, 2 min wait, fail-fast), MigrationException
- Test-first: MigrationRunnerIT 7/7 (order, skip applied, 4 concurrent replicas → exactly once, failure not recorded + lock released, expired-lock takeover, wait timeout, duplicate ids)
- Full verify ✅ · coverage 94.0% (missed: interrupted-sleep path, main())

### [2026-11-30] [EXECUTE] — 1.1 B2 schema migrations
- messaging.adapter.mongo: M001 conversations validator (enum, 2–256 members, DIRECT = 2 + directKey via anyOf), M002 messages validator, M003 five indexes; gateway.adapter.mongo: M004 devices.userId
- shared.migration.MongoSchema.ensureValidator (create or collMod, strict/error)
- Test-first: SchemaIntegrityIT 18 (red 12/18 before migrations → green), +1 MigrationRunnerIT for collMod path
- Docs: ADR-7 added; Mongock references replaced (CLAUDE.md, database, stories)

### [2026-11-30 23:00] [SHIP] — Story 1.1 Mongo migrations
- Summary: feature/1.1-mongo-migrations @ 2ffbd97 pushed; PR #2 → main (https://github.com/rhorba/hdra/pull/2)
- CI: run 46516889156 green (api, web, security, images)
- Status: complete

### [2026-11-30 23:30] [PLAN] — Story 1.2 conversations REST (🟢)
- B1 create + list: ConversationsApiIT first (MockMvc + jwt()), then domain/application/adapter in messaging; add starter-validation; ProblemDetail errors.
- B2 members PATCH: admin-only add/remove, self-leave, last-admin guard, 256 cap, DIRECT → 409; authz tests.
- B3 verify + ship: coverage ≥80%, Trivy, stories doc (+3.0 user directory), PR, CI green.
- Awaiting owner confirmation.

### [2026-11-30 23:40] [PLAN] — Story 1.2 revised for 🟡 (supersedes previous plan)
- B1 users module: M005 users validator+indexes, JWT upsert filter (once/h per node), GET /users?q= (prefix, 2–50 chars, max 20, excludes self, returns id+name only).
- B2 create + list conversations, memberIds validated against the directory (400 lists unknown ids).
- B3 members PATCH (admin, self-leave, last-admin, 256 cap, DIRECT 409).
- B4 verify + ship; docs: architecture adds `users` module, system design REST list, stories 1.2 text.
- Awaiting owner confirmation.

### [2026-11-30 23:45] [PLAN] — Story 1.2 back to 🟢 plan (23:30 entry); 🟡 plan withdrawn
- Awaiting owner confirmation.

### [2026-11-30 23:59] [EXECUTE] — 1.2 Batch 1: create + list conversations
- ConversationsApiIT (17) written first; red on 404 for every test, then green.
- messaging: domain (Conversation, Member, enums), application (ConversationService, repository port, rule exception), adapter/mongo repository, adapter/web controller + ProblemDetail advice; starter-validation; spring.mvc.problemdetails.enabled.
- Full verify: 45 tests pass, ModularityTest green, line coverage 96.6%.

### [2026-12-01 00:30] [EXECUTE] — 1.2 Batch 2: PATCH members
- ConversationMembersApiIT (18) written first; 16 red (404), then green.
- Rules: ADMIN add/remove, self-leave, last admin 409, 2–256 members 409, DIRECT 409, non-member/unknown/malformed id 404, empty/overlap/bad id 400.
- Atomicity: CAS on new `membersVersion` (absent = 0) + pipeline update ($filter/$concatArrays, $literal ids) keeps other member fields (2.2 receipts). 8 concurrent adds all kept (retry ≤10).
- Full verify: 63 tests pass, ModularityTest green, line coverage 98.1%.

### [2026-12-01 00:40] [SHIP] — Story 1.2 conversations REST
- Summary: feature/1.2-conversations-rest @ a66fe75 pushed; PR #3 (https://github.com/rhorba/hdra/pull/3).
- CI: green on run 46544951319 (api, web, security, images).
- Status: complete

### [2026-12-01 09:20] [QUICK] — SonarCloud token + project setup
- Specialist: devops-devsecops
- Understand: owner asked for browser help to get SONAR_TOKEN.
- Approach: owner signed in and generated/pasted the token themselves; Claude navigated, imported nothing but `hdra` (key rhorba_hdra), checked Automatic Analysis was off, typed only the secret name.
- Result: SONAR_TOKEN secret added (gh secret list). CI main run 46558046352: first attempt red — quality gate "Not computed" on first analysis (scanner treats NONE as fail); re-run → QUALITY GATE STATUS: PASSED, all 4 jobs green.
- Verify: CI green on main (2f01b6d); Sonar: 97.5% coverage, 0 bugs, 0 vulns, 1 BLOCKER smell (java:S2699 ModularityTest has no assertion) to fix.

### [2026-12-01 09:55] [SHIP] — ADR-8 SeaweedFS decision + Sonar S2699 fix
- Summary: chore/sonar-and-storage-decision @ 19d4550 pushed; PR #4 (https://github.com/rhorba/hdra/pull/4).
- CI: green on run 46617783663 (api + SonarCloud gate PASSED, web, security, images).
- Status: complete

### [2026-12-01 10:30] [EXECUTE] — 0.4 spike: access to OCI k3s
- Found via console: node mizan-node 144.24.200.83 (A1 4 OCPU/24 GB, eu-marseille-1); no OCI load balancer in the path (Traefik on the node, 80/443 open).
- SSH blocked: owner's ISP IP changed. Owner approved updating the SSH rule; done the documented way (mizan-v2 infra/terraform/main admin_cidr 196.75.208.53/32 → 196.75.112.116/32, pinned terraform 1.16.5 image). Plan: 1 change, 0 add, 0 destroy; applied. Port 22 open from owner IP only.

### [2026-12-01 11:00] [PLAN] — 0.4 spike run
- Namespace hdra-spike: stdlib Python WS echo (python:3.13-alpine, UID 10001, ConfigMap code), Service, IngressRoute Host(`ws-spike.144.24.200.83.sslip.io`) on websecure with Traefik default TLS (no LE cert).
- Laptop client (stdlib): A) 10 min, ping + echo every 25 s; B) one message, 10 min silent, one message. Both in parallel.
- Then delete namespace; record results in devops doc + Mizan note. Artifacts in spikes/0.4-ws-traefik/.

### [2026-12-01 11:35] [EXECUTE] — 0.4 spike run on OCI k3s
- Deployed ns hdra-spike (stdlib Python echo, UID 10001, read-only FS, 200m/64Mi limits; IngressRoute ws-spike.144.24.200.83.sslip.io, Traefik default TLS).
- A: ping+echo every 25 s → PASS, 24 rounds, held 603 s, 94–110 ms. B: 600 s silent → PASS, echo after silence.
- Namespace deleted (NotFound confirmed, no spike IngressRoute left). Server-log tracebacks = readiness tcpSocket probes (no request bytes), not WS drops.
- Docs: devops (results + LB note), stories 0.4 done, PRD risk row.

### [2026-12-01 11:55] [SHIP] — Story 0.4 WebSocket spike
- Summary: spike/0.4-ws-traefik @ c65e860 pushed; PR #5 (https://github.com/rhorba/hdra/pull/5). CI green (api+Sonar, web, security, images). SSH tunnel closed.
- Status: complete

### [2026-12-02] [PLAN] — 1.3 gateway (🟢), awaiting owner confirmation
- HANDOFF Backend Dev → Scrum Master: option 🟢 picked; batch it. Scrum Master → Backend Dev: 3 batches below.
- B1 protocol: Frame sealed types + FrameCodec (16 KB, Bean Validation) + SessionRegistry, unit tests.
- B2 handler: WebSocketConfig /ws + origin, security permit, GatewayHandler (5 s deadline, auth via JwtDecoder, exp close, ping/pong), GatewayIT.
- B3 verify/ship: spec + quality review, mvn verify, coverage ≥ 80 %, PR.

### [2026-12-02] [EXECUTE] — 1.3 Batch 1 done: protocol + registry
- Owner confirmed plan ("start"). Test-first: red (missing classes) → green.
- gateway/adapter/ws: ClientFrame (auth, ping), ServerFrame (authenticated, pong, error), FrameCodec (16 KB byte cap, MALFORMED/UNKNOWN_TYPE/INVALID/TOO_LARGE, own Jackson 3 mapper, unknown fields ignored), SessionRegistry (one session per device, safe late removal).
- FrameCodecTest 17 + SessionRegistryTest 4 + ModularityTest 2: green.

### [2026-12-02] [EXECUTE] — 1.3 Batch 2 done: /ws wiring + handler
- WebSocketConfig (/ws, origins from APP_CORS_ORIGIN, 16 KB container buffers, 60 s idle), GatewayProperties, SecurityConfig permits the /ws handshake.
- GatewayHandler: 5 s auth deadline (4401), JwtDecoder on first frame, close at token exp (4401), same-device reconnect closes old (4409), oversize 1009, bad frame after auth → error frame, ping → pong; per-connection monitor guards auth vs timer races.
- GatewayIT 11/11 green (stub JwtDecoder, 1 s deadline). Docker Desktop engine was down; restarted it locally.

### [2026-12-02 17:25] [SHIP] — Story 1.3 WebSocket gateway (PR #6)
- Summary: feature/1.3-ws-gateway @ 1caae87, PR https://github.com/rhorba/hdra/pull/6.
- CI: run 1 red (Sonar gate, S2445) → fixed → run 2 green (api verify + Sonar, web, Trivy, image).
- No video: backend-only story, not a version completion (rule 9).
- Status: complete

### [2026-12-02] [PLAN] — 1.4 send (🟡), awaiting owner confirmation
- PR #6 merged; feature/1.4-send rebased onto main.
- HANDOFF Backend Dev → Scrum Master → Backend Dev: 3 batches.
- B1 messaging core: BodyCipher (AES-256-GCM, HDRA_MASTER_KEY, fail fast) · message repo (ack lookup, $inc+membership, MAJORITY insert, dup → original) · public MessageSender API · SeqOrderingIT + DedupeIT.
- B2 gateway: send/ack frames, per-user Bucket4j bucket (local), wiring + GatewayIT cases, config + .env.example.
- B3: spec + quality review, verify + coverage, docs (protocol codes, interim-encryption note), PR + CI.

### [2026-12-02] [EXECUTE] — 1.4 Batch 1 done: messaging send core
- Owner confirmed plan ("start"). Tests written before code (red not run separately this batch; first run caught a test bug: empty-key message check).
- Public ma.hdra.messaging.MessageSender (Ack | Rejected NOT_MEMBER/INVALID); SendMessageService validate → findAck → seal → $inc+membership → MAJORITY insert (dup → original ack).
- AesGcmBodyCipher (AES-256-GCM, random IV, conversationId as AAD, keyVersion 1, fail-fast HDRA_MASTER_KEY); MongoMessageRepository; conversationId stored as ObjectId.
- Config: hdra.crypto.master-key, .env.example note, compose app passes HDRA_MASTER_KEY, tests register a random key.
- Green: AesGcmBodyCipherTest 10, SeqOrderingIT 1 (1000 unique seqs), DedupeIT 3, MessageSenderIT 5, SchemaIntegrityIT 18, ModularityTest 2.

### [2026-12-02] [EXECUTE] — 1.4 Batch 2 done: gateway send path
- ClientFrame.Send {clientMsgId, conversationId, messageType: TEXT, body} (renamed from `type`: that is the frame discriminator; system design updated), ServerFrame.Ack {clientMsgId, seq, serverTs ms}, error frames carry clientMsgId.
- SendRateLimiter: Bucket4j 8.14.0 per user on this node (burst 20, 5/s), dropped on the user's last close → RATE_LIMITED. Storage failure → error UNAVAILABLE, socket kept (client retries with the same clientMsgId).
- Full verify: unit 42/42, IT 89/89, coverage gate met.

### [2026-12-02 19:15] [SHIP] — Story 1.4 send (PR #7)
- Summary: feature/1.4-send @ 9fc9750, PR https://github.com/rhorba/hdra/pull/7.
- CI: run 1 red (Sonar S6218) → fixed → run 2 green (api verify + Sonar, web, Trivy, image).
- No video: backend-only story (rule 9).
- Status: complete

### [2026-12-06] [PLAN] — Story 1.5 history (joinedSeq cutoff)
- B1 docs+data: DB/system-design docs; Member.joinedSeq (absent=0) stamped from $lastSeq inside the changeMembers pipeline; M005 backfill joinedSeq=0 (arrayFilters, idempotent); M006 validator requires joinedSeq.
- B2 endpoint: MessageRepository.findPage(after,before,limit) seq-desc; MessageHistoryService (member → page → open; tampered → unreadable); GET /conversations/{id}/messages {messages, nextBeforeSeq}.
- B3: HistoryApiIT + M005 IT + unit tests; suite, coverage ≥80 %, security pass; PR + CI.
- Rejoin = fresh joinedSeq (sees only post-rejoin). Awaiting owner confirmation.

### [2026-12-06] [EXECUTE] — Story 1.5 Batch 1 (docs + joinedSeq + migrations)
- HANDOFF Scrum Master → DBA → Backend Dev: plan B1 confirmed; DBA rule "nullable → backfill → constraint" applied.
- Docs: database-hdra §2 joinedSeq + rule §3.6 + §4 tests; system-design members field + history endpoint contract.
- Member.joinedSeq (founding()=0; @PersistenceCreator reads absent as 0); changeMembers pipeline stamps joinedSeq from $lastSeq via $map/$mergeObjects in the same write.
- M005 backfill (arrayFilters, idempotent); M006 validator = M001 + typed joinedSeq (long ≥ 0).
- Tests: +4 SchemaIntegrityIT, +4 ConversationMembersApiIT, M005BackfillJoinedSeqIT (6). Full suite 104 IT green + unit green.

### [2026-12-06] [EXECUTE] — Story 1.5 Batch 2 (history endpoint)
- MessageRepository.findPage(after, before, limit): {conversationId, seq ∈ (after, before)} sort seq desc, index range scan.
- MessageHistoryService: ObjectId canonicalised (AAD) → member via findById (non-member/unknown/malformed → NOT_FOUND) → cutoff joinedSeq → open each body; IllegalStateException → body null + unreadable, warn log with ids only. Entry.toString hides plaintext. nextBeforeSeq only when a full page can have older visible messages.
- GET /api/v1/conversations/{id}/messages?beforeSeq(≥1)&limit(1–100, 50).
- Tests: HistoryApiIT 15 (paging 120→50/50/20, exclusive beforeSeq, gaps, cutoff, rejoin, cutoff not bypassable via beforeSeq, 404s, 401, 400s, tamper) + MessageHistoryServiceTest 2 — green.

### [2026-12-06 12:30] [CI] — PR #8 run 47643771027: RED
- api verify passed (tests green); SonarCloud gate failed: new_reliability_rating C from java:S9354 (comparator `b - a` in HistoryApiIT:112). Coverage on new code 99.2 %, security/hotspots OK. web, Trivy pass.
- Fix: Comparator.reverseOrder(); HistoryApiIT 20/20 locally.

### [2026-12-06 12:40] [CI] — PR #8 run 47644272440: GREEN
- api verify + SonarCloud gate, images build + Trivy, security Trivy, web: all pass.

### [2026-12-06 12:40] [SHIP] — Story 1.5 history endpoint (joinedSeq cutoff)
- Summary: feature/1.5-history @ cd92f43 pushed; PR #8 open, CI green. Coverage 95.7 % (99.2 % on new code per Sonar).
- No video: not a version completion (rule 9 applies at v1.0, story 6.5).
- Status: complete

### [2026-12-06] [PLAN] — Story 2.1 fan-out (A + 🟢)
- B1 docs + messaging: MessageStored event (ciphertext only), ConversationMembers + MessageBodies public APIs, async publish after a fresh insert only (dedupe → no republish), topic bean.
- B2 gateway: RouteTable (HSET + per-field HEXPIRE 60 s, refresh on ping, Lua compare-and-delete on close); LiveDelivery API (routes → group by node → PUBLISH hdra:node:{id}); node subscriber decrypts once, pushes `msg`.
- B3 fanout @KafkaListener (group hdra-fanout, exclude sender's sending device) + CrossNodeDeliveryIT (2 contexts, shared containers) + verify/ship.
- Open: topic name hdra.chat.messages vs chat.messages (shared Kafka). Awaiting owner confirmation.

### [2026-12-06] [EXECUTE] — Story 2.1 Batch 1 (docs + publish from messaging)
- HANDOFF Scrum Master → Backend Dev: plan approved; topic hdra.chat.messages (recommendation, owner "approved").
- Docs: ADR-4 note (prefixes, ciphertext-only infra, module calls), database §5 route TTL per field + Lua CAD + hdra: channels, system design msg frame/flow/Kafka topics, stories 2.1 name.
- Public API: MessageStored (TOPIC, ciphertext only, array-safe equals, toString hides bytes), ConversationMembers, MessageBodies (Optional, never throws on bad bodies).
- SendMessageService publishes only when the insert is fresh (ack.seq == message.seq); publish failure logged by ids, ack unchanged. KafkaMessagePublisher: JSON, key=conversationId, one virtual worker (keeps node order) + bounded queue 10k (drop + warn), producer max.block.ms 2000. NewTopic 6 partitions (hdra.kafka.partitions/replicas).
- Tests: SendMessageServiceTest 5, MessagePublishIT 4. Full suite 129 IT + unit green.

### [2026-12-06] [EXECUTE] — Story 2.1 Batch 2 (routes, node channels, msg push)
- Public API gateway.LiveDelivery.deliver(event, userIds); the sending device is skipped inside the gateway (it knows devices) — moved from fanout vs plan, fanout just passes members.
- RouteTable: Lua HSET+HEXPIRE per field (route-ttl 60s) on auth and every ping; Lua compare-and-delete on close, only when no session for that device remains on this node. Redis errors logged, socket unaffected.
- RedisLiveDelivery: routes → group by node → one PUBLISH hdra:node:{id} (NodePayload targets + ciphertext event); uniform path, own node included. NodeChannelConfig listener → LocalPush: open body once (MessageBodies), msg frame to targeted sessions; unreadable → skip + warn ids.
- Placed in gateway.adapter.ws to avoid a ws↔redis package cycle. ServerFrame.Msg (toString hides body), SessionRegistry.session().
- Tests: LiveDeliveryIT 7 (route TTL, ping refresh, close per device, CAD keeps other node's route, push skips sending device + reaches sender's other device, remote node payload has no plaintext, unreadable not pushed); support.WsClient + StubJwt shared. Full suite 136 IT green.

### [2026-12-06] [EXECUTE] — Story 2.1 Batch 3 (fanout consumer + CrossNodeDeliveryIT)
- FanoutListener @KafkaListener(id fanout, group hdra-fanout, topic hdra.chat.messages): JSON → ConversationMembers.memberIds → LiveDelivery.deliver. Default error handler retries then skips.
- CrossNodeDeliveryIT (release gate 3): static shared Mongo/Redis/Kafka, two SpringApplication nodes (node-1, node-2, same master key) started via command-line args (default properties lose to application.yml placeholders), waits for all 6 partitions assigned (group starts at latest). Warm-up message, then: B laptop (node 2), B phone (node 1), A laptop (node 2) each get msg within 1 s with ack's seq/serverTs; A's sending phone gets none; non-member gets nothing. 3/3 runs green.
- Full suite: IT 138, unit 56 green; line coverage 92.9 %.

### [2026-12-06 18:50] [CI] — PR #9 run 47678732964: GREEN
- api verify + SonarCloud gate, images build + Trivy, security Trivy, web: all pass (first run).

### [2026-12-06 18:50] [SHIP] — Story 2.1 Kafka fan-out + cross-node live delivery
- Summary: feature/2.1-fanout @ 26ad835 pushed; PR #9 open, CI green. Coverage 96.2 %. Release gate CrossNodeDeliveryIT green.
- No video: not a version completion (rule 9 at v1.0, story 6.5).
- Status: complete

### [2026-12-06] [PLAN] — Story 2.2 receipts (🟢 + A)
- B1 docs + messaging: docs (protocol receipt rules, database §3.3 clamp + READ⇒DELIVERED, system-design Kafka table: no receipts topic and why); messaging.ReadCursors.advance(conv, user, upTo, kind) → one updateOne (member + lastSeq ≥ upTo in the filter, $max on members.$ cursors) → advanced or not.
- B2 receipts + gateway frame: receipts.ReceiptService (public API ReceiptRecorder) → ReadCursors → on advance publish ReceiptAdvanced; ClientFrame.Receipt (upToSeq ≥ 1, kind enum) → GatewayHandler → recorder (no reply).
- B3 fan-out + verify/ship: fanout @EventListener → recipientsOf(conv, upTo) → LiveDelivery.deliverReceipt (NodePayload gets a receipt kind; skip reporting device) → S→C receipt frame; ReceiptsIT across two nodes; reviews, coverage, PR, CI.
- Awaiting owner confirmation.

### [2026-12-06] [EXECUTE] — Story 2.2 Batch 1: docs + messaging cursors (209c23b)
- Docs: database §3.3 (one updateOne, membership + lastSeq ≥ upToSeq in the filter, READ ⇒ DELIVERED, updatedAt untouched, fan-out only on a move); system-design protocol rules + Kafka table without a receipts topic; architecture receipts flow via ReceiptAdvanced.
- messaging.ReadCursors (public, Kind DELIVERED|READ) → ReadCursorsService → ConversationRepository.advanceCursors: $max on members.$ cursors; advanced = modifiedCount > 0. No migration (validator allows extra member fields).
- ReadCursorsIT 9/9 test-first (red: no bean); ConversationMembersApiIT 22, ModularityTest green. Mutation: lastSeq bound removed → test fails.
- Removed a stray untracked bash.exe.stackdump from the messaging source folder.

### [2026-12-07] [EXECUTE] — Story 2.2 Batch 2: receipts recorder + gateway receipt frame
- receipts public API: ReceiptRecorder.record(user, device, conv, upTo, kind) and the in-process event ReceiptAdvanced(conv, user, device, upTo, kind). ReceiptService → ReadCursors.advance → publishes only on a move; a publish failure is logged, never thrown (the cursor is durable, sync repairs). Storage failures propagate.
- gateway: ClientFrame.Receipt (conversationId @NotBlank, upToSeq @Min(1), kind "DELIVERED|READ" checked string → INVALID, not MALFORMED) → GatewayHandler.handleReceipt → recorder; no reply in any case (no id probing), storage errors are logged.
- Tests first: ReceiptServiceTest 4/4, FrameCodecTest +7 (32), GatewayIT +2 (19/19), ReadCursorsIT 9/9, ModularityTest green (gateway → receipts → messaging; no cycle).
- Risk noted for VERIFY: receipts are not rate-limited (each one is a single conditional updateOne).

### [2026-12-07] [EXECUTE] — Story 2.2 Batch 3: receipt fan-out
- fanout.adapter.event.ReceiptFanout (@EventListener, synchronous) → ConversationMembers.recipientsOf(conv, upToSeq) → LiveDelivery.deliverReceipt.
- gateway: LiveDelivery.deliverReceipt; RedisLiveDelivery shares targetsByNode (skips the origin device) between msg and receipt; NodePayload(targets, event, receipt) with message()/receipt() factories; LocalPush sends ServerFrame.Receipt {conversationId, userId, upToSeq, kind}.
- CrossNodeDeliveryIT +2 (5/5): READ reaches sender's devices on both nodes and the reader's other device, not the reporting device; a repeat is not pushed; a member who joined after upToSeq and a non-member get nothing. GatewayIT 19/19, LiveDeliveryIT 9/9, ModularityTest green.
- Mutation: origin-device skip removed for receipts → CrossNodeDeliveryIT fails; restored.

### [2026-12-07 15:35] [CI] — PR #10 run 47842303576: GREEN
- api verify (78 unit + 157 IT) + SonarCloud gate PASSED, images build + Trivy, deps/secrets Trivy, web — all pass.

### [2026-12-07 15:35] [SHIP] — Story 2.2 delivered/read receipts
- Summary: feature/2.2-receipts @ 504752c pushed; PR #10 open, CI green. Coverage 96.2 %.
- Status: complete

### [2026-12-07] [PLAN] — Story 2.3 presence, last seen, typing (🟢 A)
- B1 docs + presence read: docs (database §5 keys, protocol typing frames, architecture module calls); RouteTable ASSIGN also SETs lastseen, close writes it too; gateway public PresenceLookup.statusOf(users); messaging ConversationMembers.membersOf; presence.adapter.web PresenceController GET → PresenceApiIT.
- B2 typing: ClientFrame.Typing → TypingThrottle (3 s) → virtual thread → membersOf (drop if not a member) → LiveDelivery.deliverTyping (NodePayload typing, skip all sender's devices) → S→C typing; tests in throttle unit test, FrameCodecTest, GatewayIT, CrossNodeDeliveryIT.
- B3 verify + ship: full suite, review, coverage, PR, CI.
- Awaiting owner confirmation.

### [2026-12-07] [EXECUTE] — Story 2.3 Batch 1: docs + presence read
- Docs: system design (REST presence endpoint, typing frames C→S/S→C, presence module line), database §5 (no presence key: online = live route; lastseen:{userId} epoch ms, 30 d; no hdra:typing channel), architecture module calls.
- gateway: RouteTable ASSIGN/RELEASE scripts stamp lastseen in the same step; public PresenceLookup.statusOf → RedisPresenceLookup (one pipeline: HLEN route + GET lastseen per user).
- messaging: ConversationMembers.membersOf (default, all current members). presence.adapter.web.PresenceController GET /api/v1/conversations/{id}/presence → other members {userId, online, lastSeenAt}; 404 for non-member/unknown/malformed.
- PresenceApiIT 5/5 test-first (online + never seen, offline after last device closes with lastSeen ≥ close, 404s incl. removed member, 401). LiveDeliveryIT 9, GatewayIT 19, GatewayRedisDownIT 2, ModularityTest green.
- Mutation: close no longer stamps lastseen → PresenceApiIT fails (test tightened to need it); restored.

### [2026-12-07] [EXECUTE] — Story 2.3 Batch 2: typing
- gateway: ClientFrame.Typing (@NotBlank conversationId) → TypingRelay: TypingThrottle (3 s per user+conversation, per node, dropped frames don't restart it, sweep each minute) → virtual thread → membersOf; non-member dropped silently → RedisLiveDelivery.deliverTyping (other members only) → NodePayload.typing → LocalPush → S→C typing {conversationId, userId}.
- Tests first: TypingThrottleTest 4, FrameCodecTest +3 (35), GatewayIT +1 (20), CrossNodeDeliveryIT +2 (7/7: both nodes, typist's other device excluded, throttled repeat, non-member reaches nobody). LiveDeliveryIT 9, ModularityTest green.
- Mutation: membership check removed → aNonMembersTypingReachesNobody fails; restored.

### [2026-12-07 18:10] [CI] — PR #11 run 47935917920: GREEN
- api verify (88 unit + 166 IT) + SonarCloud gate PASSED, images build + Trivy, deps/secrets Trivy, web — all pass.

### [2026-12-07 18:10] [SHIP] — Story 2.3 presence, last seen, typing
- Summary: feature/2.3-presence @ 5bf105b pushed; PR #11 open, CI green. Coverage 95.8 %.
- Status: complete

### [2026-12-08] [PLAN] — Story 2.4 MembershipAuthzIT (owner confirmed "start")
- B1: MembershipAuthzIT (4 caller kinds × REST messages/presence/members + WS send/receipt/typing, identical refusal, no side effects) + completeness check over registered routes and ClientFrame types + hand mutations.
- B2: send-vs-add race IT; docs (test-strategy gate 6, risks, security).
- B3: verify, coverage, review, push, PR, CI, Sprint 2 retro. No env vars; no video (no frontend yet).

### [2026-12-08] [EXECUTE] — Story 2.4 Batch 1: MembershipAuthzIT
- 7 tests: history, presence, PATCH members (404 + same body for outsider / removed member / unknown id / malformed id, conversation doc unchanged); WS send (identical NOT_MEMBER, lastSeq unchanged, no msg push), receipt and typing (no reply, no cursor move, no push); completeness check (registered RequestMappingHandlerMapping routes + ClientFrame @JsonSubTypes names == MEMBER_ONLY ∪ PUBLIC).
- Hand mutations, all killed: presence check, history member lookup, changeMembers member filter, send nextSeq members.userId filter, receipt filter widened to any member, typing membership check, completeness list.
- Test fix during build: watchers connect before the setup message and take it first (late Kafka push of seq 1 looked like a leak).
- Status: complete

### [2026-12-08] [EXECUTE] — Story 2.4 Batch 2: join race IT + docs
- MemberJoinRaceIT (messaging): 10 rounds, 3 senders × 10 sends racing an admin add after 5 acks. Join point bounded from outside (≥ highest ack before the add began, < first send begun after it returned); newcomer history = (joined, last] with no gap, recipientsOf(seq) includes newcomer iff seq > joined, live pushes = the same set, nothing else; ≥1 round has sends after the add.
- Mutations: two-write add (member first, joinedSeq stamped 30 ms later) KILLED (pre-join msg pushed live). Stale-read stamp SURVIVED: equivalent from outside (join point stays inside the concurrent window, all views agree); recorded in risks.md.
- Docs: test-strategy gate 6 (identical refusal, completeness check, race IT), security §authz pointer, risks.md race item closed.
- Status: complete

### [2026-12-08] [SHIP] — Story 2.4 MembershipAuthzIT + join race IT (Sprint 2 end)
- Summary: feature/2.4-membership-authz pushed (e9932c2), PR #12.
- CI: GREEN — api verify + SonarCloud, images build + Trivy, security Trivy, web lint/test/build.
- Video: n/a (no frontend yet; backend-only sprint).
- Status: complete

### [2026-12-08] [RETRO] — Sprint 2 (2.1 fan-out, 2.2 receipts, 2.3 presence/typing, 2.4 authz gate)
- Went well: four stories shipped green, coverage 95.8–96.2%; hand mutations on every security-relevant check; independent review caught real issues each story (2.3 typing flood, 2.4 Kafka assignment flake + hang).
- To improve: mutation script read a spotless failure as "survived" → always pass -Dspotless.check.skip=true for mutants; first Kafka push in a fresh context needs partition assignment (now support/FanoutReady — reuse it in new ITs); a self-consistent assertion (race IT vs stored joinedSeq) needs an outside bound.
- Carry-over: per-user frame limits for receipt/typing (4.3); NodePayload cross-version test; prod Redis ≥ 7.4 (6.1); client re-sync after first pong (3.2); gate 6 cases for sync (3.1), presign (4.1), summary.

### [2026-12-08] [PLAN] — Story 3.1 sync (owner confirmed)
- B1: findAfter + member sync view (cursors), SyncService (clamp to joinedSeq, 200/conv, 1000/response, decrypt), POST /api/v1/sync controller + unit tests.
- B2: OfflineSyncIT (gate 4 + caps, cutoff, read state, ignored cursors, unreadable, 401/400), MembershipAuthzIT sync case + mutations, docs.
- B3: verify, coverage, review, push, PR, CI.

### [2026-12-08] [EXECUTE] — Story 3.1 Batch 1: sync server side
- Ports: MessageRepository.findAfter (ascending, same index); ConversationRepository.findSyncViews (projection: lastSeq + members' joinedSeq/cursors, updatedAt desc) with SyncView/MemberCursors records — Member left untouched.
- SyncService: canonical ids (case, duplicates → max, malformed dropped), clamp to joinedSeq, skip quiet unasked conversations, 200/conversation via take+1 (gaps never read as more), 1000/response budget with top-level hasMore, read state (mine + others). History's entry reader shared (static read).
- SyncController POST /api/v1/sync, Bean Validation on map size/keys/values.
- SyncServiceTest 9/9 (one test-side fix: a conversation without a cursor counts from the join). ModularityTest green.
- Note: controller behaviour (400/401/shape) is tested in OfflineSyncIT (B2), not a web-slice test. MembershipAuthzIT completeness red until B2 adds the sync case (expected).
- Status: complete

### [2026-12-08] [EXECUTE] — Story 3.1 Batch 2: OfflineSyncIT, gate 6 sync case, docs
- OfflineSyncIT 7/7: gate 4 (5 seen, 30 missed offline → exactly seqs 6..35 with bodies in order, re-sync returns none), 230 → 200 + hasMore then 30, join cutoff with and without cursor, read state (ticks for the sender, myLastReadSeq for the reader's other device), unreadable body, empty answer and `{}` body, 401 and 400 (negative, null, long key, non-number, 1001 cursors).
- Bug found by the IT: MongoConversationRepository.longOr unboxed a null default in a mixed ternary (NPE whenever a cursor was unset); fixed with Long.valueOf. Fake-repo unit tests could not see it.
- MembershipAuthzIT: POST /api/v1/sync is MEMBER_ONLY; for all 4 callers a foreign cursor leaves the answer identical to no cursor and leaks nothing. 8/8 green.
- Mutations (spotless skipped): join clamp ignoring cursor, no clamp, no hasMore look-ahead, any-conversation-any-member → KILLED; quiet-conversation skip removed → KILLED by SyncServiceTest.
- Docs: system design §sync (shape, caps, authz, 1000-conversation limit), database §3.6 read path, security entry points.
- Status: complete

### [2026-12-08 17:05] [SHIP] — Story 3.1 offline sync (POST /api/v1/sync, release gate 4)
- Summary: feature/3.1-offline-sync @ 7842fad pushed; PR #13 opened
- CI: PR #13 all green (api verify + SonarCloud, images build + Trivy, security Trivy, web)
- Status: complete

### [2026-12-08 19:10] [PLAN] — Story 3.2 React client core (option A), awaiting confirmation
- B1 foundation: deps, env + .env.example, Vite proxy, frame types, Dexie schema, auth module
- B2 core: ChatSocket, OutboxQueue, MessageStore + sync + GapRepairTest, HdraClient wiring
- B3: React provider + sign-in gate + status; docs; verify (lint, tests, coverage ≥80, build, review); ship

### [2026-12-08 19:55] [EXECUTE] — Story 3.2 Batch 1 done
- deps dexie, oidc-client-ts, fake-indexeddb; web/.env.example; Vite proxy /api + /ws (HDRA_API_TARGET)
- core/config.ts, protocol.ts (frames + sync shapes), db.ts (per-user Dexie DB, deviceId), auth.ts (PKCE, InMemoryWebStorage, renew ≥30 s before expiry, code stripped from URL)
- 21 Vitest tests green; tsc + lint clean

### [2026-12-08 20:40] [EXECUTE] — Story 3.2 Batch 2 done
- ChatSocket, OutboxQueue, httpSync, MessageStore (gap repair), HdraClient; GapRepairTest 7 cases (gate 5)
- 70 Vitest tests green; coverage 97.07 stmts / 92.85 branches; tsc + oxlint clean
- Correction: fake timers stall fake-indexeddb → outbox/client timer tests use short real delays (periodicSyncMs, retryMs injectable)

### [2026-12-08 22:55] [SHIP] — Story 3.2 React client core (release gate 5)
- Summary: feature/3.2-web-client @ b601575 pushed; PR #14 opened
- CI: PR #14 all green (api verify + SonarCloud, images build + Trivy, security Trivy, web lint + test + build)
- Status: complete

### [2026-12-09 09:20] [PLAN] — Story 3.0 user directory (option A), awaiting confirmation
- B1 users module: API, Mongo adapter + M007 (validator, nameLower index), service (record with cache, search, unknown), GET /users, REST filter, WS auth hook; tests
- B2 messaging validation (direct peer, group members, added members) + test migration (register users) + MembershipAuthzIT/ModularityTest
- B3 docs, full verify (≥80%), review, ship

### [2026-12-09] [PLAN] — Story 3.0 plan confirmed by user ("start"); EXECUTE Batch 1 begins

### [2026-12-09] [EXECUTE] — Story 3.0 Batch 1: users module
- New module `ma.hdra.users`: public `UserDirectory` (record(Jwt), unknown(ids)); `UserDirectoryService` (name → preferred_username → id, 100 code points; per-node recently-recorded map, 1 h refresh, 10k cap; search q 2–64 / limit 1–20); `MongoUserRepository` (upsert with $setOnInsert createdAt; anchored Pattern.quote prefix on nameLower); M007 `007-users-collection` (validator + nameLower_id index); `GET /api/v1/users`; `RecordCallerFilter` (REST); GatewayHandler records on auth.
- Tests: UserDirectoryServiceTest 10/10; UsersApiIT 10/10 (REST + WS recording, prefix/case/order, regex text-only, limit, 400s, 401, validator, explain shows bounded index range ≤2 keys); ModularityTest pass.
- Note: MembershipAuthzIT will flag the new route until Batch 2 task 2.3.

### [2026-12-09] [EXECUTE] — Story 3.0 Batch 2 approved ("go ahead")

### [2026-12-09] [EXECUTE] — Story 3.0 Batch 2 + 3: messaging rejects unknown ids, tests migrated, docs
- ConversationService(…, UserDirectory): unknown DIRECT peer (only when creating), GROUP members, added members (after authz) → 400 "Unknown users: …" (10 shown + "and N more"); removals and caller unchecked.
- support/KnownUsers helper; 15 IT files register their ids; new negative cases (ConversationsApiIT ×3, ConversationMembersApiIT ×3); MembershipAuthzIT PUBLIC += GET /api/v1/users.
- Docs: system design (users collection, REST, rules), database (validator, index), security (scraping/open registration, impersonation accepted, PII), architecture (module).
- Independent review: PASS, 0 critical/high; doc fixes applied for findings 1–3; 4 (email kept, approved scope) and 5 (sync write) accepted → risks.md.

### [2026-12-09 15:40] [CI] — PR #15 red: SonarCloud quality gate (new reliability rating C: 4× java:S8745, two @BeforeEach in one class). Tests green in CI. Fix: registration folded into each class's single @BeforeEach.

### [2026-12-09 16:00] [CI] — PR #15 green: api verify + SonarCloud, images + Trivy, security Trivy, web all pass

### [2026-12-09 16:00] [SHIP] — Story 3.0 user directory
- Summary: feature/3.0-user-directory pushed (a28f00a, 0d65dbd, 0c9c1be); PR #15 open, CI green; awaiting user merge
- Status: complete

### [2026-12-10] [PLAN] — Story 3.3 plan (option A) confirmed ("start"); EXECUTE Batch 1 begins

### [2026-12-10] [EXECUTE] — Story 3.3 Batch 1: data layer + API names
- API: UserDirectory.namesOf; every conversation response carries members[].name (directory name, else id), one directory query per response. Tests: ConversationsApiIT 21/21 (+names case), UserDirectoryServiceTest 11/11, ModularityTest pass.
- Web: api.ts (restApi: conversations, startDirect, searchUsers, ApiError with problem detail); db v2 `conversations` table; ConversationsRepo (refresh single-flight + follow-up, drops stale rows on a non-full page, ensure() for unknown ids, startDirect); ReceiptSender (DELIVERED/READ up to the store cursor, rising only, coalesced 300 ms, kept while offline, READ applied locally); views.ts (tickOf all-others rule, unreadCount, titles, previews, chatItems); OutboxQueue.retry; HdraClient wires them (refresh on connect, ensure on change, receipts flushed after connect sync, markRead).
- Web tests: 115/115 (api 6, conversations 6, receipts 7, views 8, outbox retry, client +2); tsc + oxlint clean.

### [2026-12-10] [EXECUTE] — Story 3.3 Batch 2 approved ("go ahead")

### [2026-12-10] [EXECUTE] — Story 3.3 Batch 2: chat screens
- web/src/chat: useLiveQuery (Dexie liveQuery), queries (conversationSummaries, chatData), ConversationList (title/preview/unread, newest first, empty state), ChatView (header + back, marks READ while open and the tab visible), MessageList (role=log polite, own/other bubbles, group sender names, unreadable text, ticks with sr-only labels, "Not sent, tap to retry"), Composer (Enter/Shift+Enter/IME, blank disabled, 4000 max, restore on failure), OfflineBanner (journey 3 copy), NewChatDialog (debounced search from 2 chars, aborts stale searches, server detail on failure, Escape/close, focus returns), ChatHome (two screens narrow, split md+). App renders ChatHome; header status shortened.
- Tests: 130/130 stable over 5 runs (ChatHome 12 incl. pending→sent→delivered→read, retry, hidden-tab READ; Composer 3; App updated to a real test client); tsc + oxlint clean (fixed set-state-in-effect by deriving dialog state).

### [2026-12-10] [VERIFY] — Story 3.3 Batch 3 approved ("go ahead"); full verify started

### [2026-12-11 09:20] [PLAN] � story 3.4 Playwright E2E
- Batch 1 setup (karim seed, Playwright config, helpers); Batch 2 scenarios (1:1 ticks, second device, offline, group read-by via API, mobile); Batch 3 CI job + VERIFY + PR.
- Group created through the API (no group UI yet); 'Read by N of M' panel deferred.
- Status: approved


### [2026-12-11 10:40] [EXECUTE] � 3.4 batches 1+2: Playwright setup + scenarios
- karim seeded in the realm; Playwright 1.66 (Chromium), users setup project, desktop + phone projects, tsconfig.e2e.json, vitest scoped to src/.
- Scenarios: 1:1 sent->delivered->read, second device, offline->online (socket cut via routeWebSocket: Chromium offline keeps open WS), group read-by (group via API), phone layout.
- compose: HDRA_MONGO_DB override so E2E runs use hdra_e2e, not the dev DB.
- Local: 8/8 pass; --repeat-each 3: 18/18.


### [2026-12-11 11:25] [EXECUTE] � 3.4 batch 3: CI e2e job + recordings
- ci.yml: e2e job (Jib image, compose --wait, 1 API replica, Playwright, reports + compose log on failure), continue-on-error until stable.
- Videos via recordVideo per device context (config video covers fixture contexts only).
- VIDEO_RECORDED: .recordings/s3-e2e-2026-12-11/ (11 webm: 1:1, second device, offline, group, phone). .recordings/ gitignored.
- Stale Vite lock (dead PID reused by WmiPrvSE) removed from node_modules/.vite/lock.


### [2026-12-11 12:05] [CI] � PR #17 checks
- api, web, security, images, e2e: all green. e2e log: 8 passed (31.1s) on ubuntu-latest.

### [2026-12-11 12:05] [SHIP] � story 3.4 Playwright E2E + CI job
- Summary: test/3.4-playwright-e2e pushed, PR #17 open, CI green.
- Status: complete


### [2026-12-11 12:55] [PLAN] � story 4.1 media (API PR)
- B1 SeaweedFS compose + MediaStore adapter + POST /media/presign; B2 IMAGE schema/M008, send variant with HEAD check, media in all message views, GET /media/{c}/{id} -> {url, expiresAt}; B3 thumbnail consumer (group hdra-media on hdra.chat.messages, 40 MP cap, TwelveMonkeys webp), docs. PR 2 web after.
- Design deltas: JSON URL instead of 302 (img cannot carry bearer); no hdra.chat.media topic (second consumer group).
- Status: approved


### [2026-12-11 13:20] [EXECUTE] � 4.1 task 1.1 SeaweedFS in compose
- chrislusf/seaweedfs:4.57 (server -s3 :8333), identity deploy/seaweedfs/s3.json, /healthz check, seaweed-data volume; app env S3_*/AWS_* wired; .env.example adds S3_PUBLIC_ENDPOINT, S3_CREATE_BUCKET.
- Env names: kept the existing AWS_ACCESS_KEY_ID/AWS_SECRET_ACCESS_KEY and S3_REGION=eu-west-3 from .env.example instead of the proposed S3_ACCESS_KEY/S3_SECRET_KEY.
- Tasks 1.2+1.3 (MediaStore + presign) dispatched to cts:implementer.


### [2026-12-11 15:10] [EXECUTE] � 4.1 tasks 1.2+1.3 MediaStore + presign
- cts:implementer built media module (S3 adapter on AWS SDK v2 + url-connection-client, MediaProperties, PresignService, MediaController), SeaweedFS Testcontainer, MediaPresignIT (real PUT), MembershipAuthzIT presign cases.
- Spec review: FAIL (SDK netty-nio-client still bundled; credential chain skipped profile/web-identity/container) -> fixed -> PASS.
- Quality review: PASS; mediums: fail-unsafe S3_ENDPOINT default + implicit local identity (fixing: blank default, explicit S3_LOCAL_IDENTITY opt-in), presign not rate-limited (story 4.3), SeaweedFS in every IT context (accepted). Lows: single credentials bean, imports (fixing).


### [2026-12-11 16:05] [EXECUTE] - 4.1 Batch 2 (tasks 2.1-2.4) dispatched
- HANDOFF orchestrator -> cts:implementer (backend-dev): IMAGE schema + M008, send IMAGE with HEAD check, media {id,mime,size,w,h} in MessageStored/NodePayload/msg/history/sync, GET /media/{c}/{id}?variant -> {url, expiresAt}.
- Boundary decision: messaging exposes a public SPI (MediaObjects-style) implemented by media, so messaging never depends on media (no Modulith cycle). Membership is checked before the HEAD so a non-member cannot learn whether an object exists.

### [2026-12-11 17:10] [EXECUTE] - 4.1 Batch 2 image messages implemented and reviewed
- cts:implementer: MessageMedia + M008 validator, MessageSender.Content (Text|Image), SPI messaging.MediaObjects implemented by media.MediaObjectsService (HEAD after membership), media {id,mime,size,w,h} in MessageStored/Msg/history/sync, GET /api/v1/media/{c}/{id}?variant -> {url, expiresAt} with {key}-thumb fallback (MediaKeys). ImageMessageIT, GatewayHandlerSendTest, MediaObjects/MediaView tests, SchemaIntegrityIT + MediaPresignIT + MembershipAuthzIT cases.
- Full verify (orchestrator, -Xmx1g after the implementer's run was killed for memory): BUILD SUCCESS, 179 unit + 230 IT, lines 96.70%.
- Spec review: PASS. Quality review: PASS; mediums being applied (drop test-only public send(String) overload; mapping moved to MessageMedia.toWire()). Lows accepted: float-as-int coercion on w/h (range-checked, thumbnail job measures real size), later joiner can view pre-join media by UUID (unguessable), old node pushes IMAGE without media during rollout (sync heals), two HEADs per thumb view (replace with message thumbKey later).
- Deviation accepted: blank TEXT now INVALID with clientMsgId (web outbox already blocks blank bodies).

### [2026-12-11 17:55] [EXECUTE] - 4.1 Batch 2 committed, Batch 3 dispatched
- Quality fixes applied (public send(String) overload removed; MessageMedia.toWire()); verify BUILD SUCCESS 180 unit + 230 IT, lines 96.69%. Commit 14b9d92 (local).
- HANDOFF orchestrator -> cts:implementer (backend-dev): ThumbnailListener (group hdra-media on hdra.chat.messages, IMAGE only), header-first 40 MP cap, subsampled decode, Thumbnailator JPEG <=320 px on white, TwelveMonkeys webp, MediaProcessing API in messaging (conditional $set while PENDING), docs (system design, database, security).

### [2026-12-11 19:00] [EXECUTE] - 4.1 Batch 3 thumbnails reviewed
- cts:implementer: ThumbnailListener (hdra-media), ThumbnailService/Maker, MediaStore get/put, messaging MediaProcessing (conditional $set while PENDING), docs. Verify 208 unit + 234 IT, lines 96.67%.
- Spec review: PASS. Quality review: FAIL (high: lossless WebP decodes full raster despite subsampling + Error escapes and stops the Kafka container; high: EXIF orientation ignored). Sent back with mediums (JPEG progressive native buffers -> 24 MP cap; retry backoff scoped to media-thumbnails) and lows (docs FAILED causes, bomb/Error tests). Decided caps: PNG 40 / JPEG 24 / WebP 16 MP.

### [2026-12-11 21:10] [CI] - PR #18 checks (run 48766363728)
- web, security (Trivy), e2e: pass. api: tests green but SonarCloud quality gate FAILED on new_reliability_rating (1 MAJOR bug: record ThumbnailMaker.Thumbnail with byte[] lacks content equals/hashCode/toString).
- Fix: content-based equals/hashCode + length-only toString (same pattern as Message) + unit test; ThumbnailMakerTest 18/18, ThumbnailServiceTest 9/9.

- Rerun (48767581107): Sonar gate still red, now 1 CRITICAL bug java:S5845 in my new test (isNotEqualTo with a String). Changed to isNotEqualTo(null); ThumbnailMakerTest 18/18.

### [2026-12-11 21:55] [CI] - PR #18 checks (run 48768630145)
- api (verify + SonarCloud gate OK), web, security, images (build + Trivy), e2e: all green.

### [2026-12-11 21:55] [SHIP] - story 4.1 API (PR 1 of 2)
- Summary: feature/4.1-media-upload pushed (3a929b7, 14b9d92, 8f2a5e4, c23008e, ed6a92a), PR #18 open, CI green.
- Status: complete

### [2026-12-12 10:10] [PLAN] — 4.1 PR 2 (web media) confirmed
- Batch 1 core (protocol/Dexie media, api presign+view, imageEncode, mediaUpload), Batch 2 UI (composer attach/paste/progress, ImageBubble, tests), Batch 3 Playwright photo scenario + VERIFY + PR/CI. Owner: "yes".
- HANDOFF: Orchestrator → Frontend Dev. Context: API contract live (PR #18). Need: Batch 1 core, test-first. Constraints: framework-free core, Dexie, no offline image outbox, URLs never persisted/logged.

### [2026-12-12 10:50] [EXECUTE] — 4.1 web Batch 1 (core) done
- protocol MediaRef + IMAGE send frame; StoredMessage/OutboxEntry.media (no Dexie version bump: unindexed field); outbox.enqueueImage/nextId; store + client keep media, body null; previewOf "Photo".
- api.presign/mediaUrl; MediaUrls (memory-only, shared in-flight, 60 s refresh margin); imageEncode (createImageBitmap from-image, <=2048 px, white bg, JPEG 0.85, 5 MB check); ImageUploads (encode → presign → XHR PUT with progress → outbox.enqueueImage under the upload id; failed/retry/dismiss; local preview by media id).
- Core: 17 files / 136 tests green; tsc + oxlint clean. Inline execution (no subagents) to keep cost down.

### [2026-12-12 11:40] [EXECUTE] — 4.1 web Batch 2 (UI) done
- Composer: attach button (SVG paperclip, hidden multi-file picker, input reset), paste of clipboard images; visible role=alert for ImageError, generic line otherwise.
- ImageBubble: Photo (box from stored w/h via views.displaySize, 240×320 cap; thumb → full fallback on load error → "Photo unavailable"); PhotoViewer dialog (focus on close, Tab held, Escape/backdrop/close button; focus returns to the bubble explicitly — click does not focus buttons in Safari).
- MessageList: upload bubble (local preview, progressbar 0–100, retry/remove), queued and stored photos; ChatView wires uploads (useSyncExternalStore on a version counter) and a MediaSource (local preview first, else MediaUrls).
- Fix found by tests: upload bubble vanished before the outbox row rendered → upload kept as `sent` for 5 s; chatItems hides uploads whose id is queued or stored.
- Web: 173 tests green; coverage lines 98.61 / branches 94.31; tsc + oxlint clean.

### [2026-12-12 12:50] [SHIP] — 4.1 web: photos (PR #19)
- Summary: feature/4.1-media-web @ 2e74c2a pushed; PR https://github.com/rhorba/hdra/pull/19. CI watch started.
- Status: complete (pending CI)

### [2026-12-12 13:02] [SHIP] — 4.1 web: CI lint fix pushed to PR #19
- Summary: feature/4.1-media-web, prettier fix on e2e/media.e2e.ts; first CI run red on web lint only.
- Status: complete (pending CI)

### [2026-12-12 13:10] [CI] — PR #19 run 48954935148
- web ✅, e2e ✅ (9 passed incl. media.e2e.ts photo scenario, 3.4 s), security ✅, api ❌ Maven Central HTTP 429 resolving spring-boot-maven-plugin (transient, no api change in this PR) → rerun --failed.

### [2026-12-12 13:20] [CI] — PR #19 api rerun in progress
- Local watcher was stopped by Claude Code (machine low on memory); not restarted. api job rerun in_progress on GitHub; web/e2e/security green.

### [2026-12-12 13:35] [CI] - PR #19 merged (e256263); main CI green
- Run 48956533231 on main: success (all jobs, incl. api after the 429 rerun on the PR). Story 4.1 complete (API #18 + web #19).

### [2026-12-13 10:20] [PLAN] — 4.2 envelope encryption: 3 batches proposed, awaiting confirmation

### [2026-12-13 10:25] [EXECUTE] — Batch 1 started (plan confirmed by owner); dispatching cts:implementer

### [2026-12-13 14:20] [EXECUTE] — Batch 1 spec review PASS; follow-up: conversationId → ObjectId sent to implementer

### [2026-12-13 14:45] [EXECUTE] — Batch 1 done (storage + key wrapping)
- Spec review PASS; quality review PASS (0 critical/high). Committed on feature/4.2-envelope-encryption.
- Carried into Batch 2: M1 canonicalise conversationId in KeyWrapper AAD; M2 empty-after-duplicate is transient (bounded majority re-read); L3 WrappedDataKey null-safe equals; L5 rewrapAll must stop on no progress; L6 wrap rejects non-32-byte DEK.

### [2026-12-13 14:55] [EXECUTE] — Batch 2 started (owner: yes); dispatching cts:implementer

### [2026-12-13 15:10] [EXECUTE] — Batch 2 reviews: spec PASS, quality PASS (0 critical/high; 2 medium, 4 low)
- Sent all six findings back to implementer: rewrap reports remaining + scheduled re-run while previous key set (rolling-deploy stranding); key-lookup failures → ISE (one bad body never hides the page); per-key try in rewrap; coalesced DEK loads; rotate puts new latest; honest log on lost rotation race.

### [2026-12-13 15:40] [EXECUTE] — Batch 2 done: review fixes in (68 unit, EnvelopeEncryptionIT 6/6, Modularity 2/2); committed. Batch 3 (docs) inline next.

### [2026-12-13 15:55] [EXECUTE] — Batch 3 docs: database §2/§3.4, security §5 (rotation runbook + v1 limit), devops env, system design. Committed.
- HANDOFF: Orchestrator → Tester. Context: 4.2 code + docs committed (213bf37, 933c5a8, docs). Need: full api verify (-Xmx1g), coverage ≥80%, security check. Constraints: run once; clean Testcontainers after.

### [2026-12-13 16:05] [SHIP] — Story 4.2 pushed, PR #20 opened
- Summary: feature/4.2-envelope-encryption @ 6620adc → https://github.com/rhorba/hdra/pull/20
- Status: complete (CI pending)

### [2026-12-13 16:10] [QUICK] — Housekeeping: deleted merged branch and stray stackdump
- Specialist: devops-devsecops
- Understand: owner asked to delete feature/4.1-media-web (local + origin) and api/src/test/java/ma/hdra/bash.exe.stackdump
- Approach: confirmed PR #19 MERGED and branch had no non-log diff vs main, then deleted
- Result: branch removed locally and on origin; stackdump (git-ignored) removed
- Verify: git/gh output

### [2026-12-13 16:15] [CI] — PR #20 green: api verify + SonarCloud, e2e Playwright, images + Trivy, security Trivy, web — all pass

### [2026-12-13 16:50] [PLAN] — 4.3: 4 batches proposed, awaiting confirmation

### [2026-12-13 16:55] [EXECUTE] — 4.3 Batch 1 started (plan confirmed); dispatching cts:implementer

### [2026-12-13 17:40] [EXECUTE] — 4.3 Batch 1 reviews: spec PASS, quality PASS (0 critical/high; 5 medium, 5 low)
- Sent back: non-blocking async connect with separate 2 s connect timeout (no monitor across I/O on JDK 21), rediss/SSL bundle handling + URI branch tests, implicit config replacement on live keys, Decision.retryAfterSeconds rounding up, 3-failure/5 s circuit breaker, richer WARN + recovery INFO. Lows 6/9/10 → security doc notes in Batch 4.

### [2026-12-13 18:30] [EXECUTE] — 4.3 Batch 1 done: all review fixes in (RateLimiterTest 15, Properties 4, Config 6, RedisIT 7, GatewayIT 20, RedisDownIT 2, Modularity 2); committed. Batch 2 next.

### [2026-12-13 18:45] [EXECUTE] — 4.3 Batch 2 interrupted
- Implementer stopped mid-task (account usage limit). Partial, unreviewed work (RateLimited annotation, RateLimitInterceptor, RateLimitWebConfig, controller annotations, tests, application.yml limits) saved in git stash "4.3 batch 2 WIP". Not committed.

### [2026-12-14 10:20] [EXECUTE] — 4.3 Batch 2 resumed from stash
- WIP complete on inspection (all 6 /api controllers classified, interceptor, startup scope check, completeness test, IT). Fixed RateLimitWebConfigTest (startup failure has no wrapped cause; "known" matched "UnknownScope"). Unit: 34/34 green. ITs blocked: Docker Desktop not running. Spec review dispatched.

### [2026-12-14 10:45] [EXECUTE] — 4.3 Batch 2: ITs green, spec review closed, quality review dispatched
- Docker Desktop started (owner OK). Spec review: no code defects; FAIL only pending RestRateLimitIT + 2 test gaps. Closed gaps: assert $.type; new IT eachRouteIsInItsClass pins all 9 handlers to their class. Unit 34/34, IT 12/12 (RestRateLimitIT 5, RateLimiterRedisIT 7) → spec criteria met.

### [2026-12-14 11:05] [EXECUTE] — 4.3 Batch 2 done: quality PASS (0 critical/high, 3 low); committed
- Fixed lows 2 (@RateLimited only effective under /api/**, Javadoc) and 3 (hand-written 429 body kept in step with ProblemDetail, comment). Low 1 (JWT without sub passes unlimited; unreachable with Keycloak) → Batch 4 security doc notes. Batch 3 next.

### [2026-12-14 11:20] [EXECUTE] — 4.3 Batch 3 started (owner OK); dispatched cts:implementer
- Brief: atomic Lua check-and-claim on route:{userId} at auth (cap hdra.gateway.max-sockets-per-user=5; existing device never refused; pings uncapped; Redis error fails open), 4429 close before register/authenticated; web CloseCode 4429 → status tooManyConnections, backoff from max, banner; close-code line in system design.

### [2026-12-14 11:40] [EXECUTE] — 4.3 Batch 3 implemented; spec review dispatched
- Implementer: API unit 10 + IT 37 green (RouteTableRedisIT 5 new, GatewayIT +1, RedisDownIT fail-open), web 182 green, tsc/oxlint clean. Deviation: HLEN counts lazily-expired fields on Redis 7.4 → confirm with #HKEYS at cap (database doc §5 to fix in Batch 4). Added: release just-claimed route if auth deadline fired mid-claim.

### [2026-12-14 12:15] [EXECUTE] — 4.3 Batch 3: spec review PASS (round 2); quality review dispatched
- Round 1 FAIL on 2 test gaps only (cap ≥1 check; mid-claim release branch). Implementer added GatewayPropertiesTest (4) + GatewayHandlerAuthTest (3, incl. WARN has no user id); mutation check confirmed. Unit 12/12. Extra mid-claim release accepted as in scope.

### [2026-12-14 12:50] [EXECUTE] — 4.3 Batch 3 done: quality PASS (0 critical/high, 5 low); committed
- Fixed lows 1 (re-assign route after register: older socket of same device closing mid-claim could release the new route), 3 (users.record after successful claim), 5 (web test: stop() during 4429 wait). Lows 2 (mid-claim close may drop another node's route until next ping) and 4 (cap counts devices, not sockets) → Batch 4 docs. API unit 12 + IT 37 green; web chatSocket 17 green.

### [2026-12-14 13:15] [EXECUTE] — 4.3 Batch 4 started (owner OK): docs done; full verify waiting
- Docs: security §2 DoS/directory rows + new §7 Rate limits (classes, version-bump rule, fail-open incl. device cap, device-vs-socket naming, cross-node mid-claim route loss, known gaps: sub-less JWT, /api-only annotation, no per-IP, receipts/typing unlimited, hand-written 429 body); database §5 (claim script, HLEN vs HKEYS, hdra:rl key); system design limits line. Batch 1 quality lows 6/9/10 were not itemised in the logs; covered by the §7 notes as reconstructed.
- Full verify deferred: a Nuzul `mvn verify` (not ours) is running with 35 Testcontainers and ~1.8 GB RAM free; waiting for it to exit before running Hdra verify -Xmx1g.

### [2026-12-14 14:30] [SHIP] — 4.3 rate limits + device cap pushed, PR #21 opened
- Summary: feature/4.3-rate-limits pushed (7e6d7b8, 51bcc72, be7d833 + docs commit); PR https://github.com/rhorba/hdra/pull/21. VERIFY pass, coverage api 96.53% / web 98.66%.
- Status: complete pending CI (monitoring)

### [2026-12-14 14:45] [CI] — PR #21 run 49272101101: RED (transient)
- security — Trivy job failed before scanning: Maven Central answered 429 fetching spring-boot-starter-parent 4.1.2 in the cache-warm step. api verify + SonarCloud, e2e, images + Trivy, web all green. Re-ran failed job.

### [2026-12-14 15:00] [CI] — PR #21 run 49272101101 (re-run): GREEN
- All 5 jobs pass: api verify + SonarCloud, e2e Playwright, images + Trivy, security Trivy, web.

### [2026-12-14 15:40] [PLAN] — 4.4: 4 batches confirmed (API+tx; fan-out/sync/history; web; docs+ship)

### [2026-12-14 15:40] [EXECUTE] — 4.4 Batch 1 started; dispatching cts:implementer

### [2026-12-14 16:10] [EXECUTE] — 4.4 Batch 1 implemented; spec review dispatched
- Implementer: unit 111 + IT 137 green (DeleteMessageIT 13). Deviations: Testcontainers Mongo now .withReplicaSet() (was standalone; comment said otherwise); M010 validator migration (DELETE, targetSeq, deletedAt). Tx via ClientSession.withTransaction (driver retries). Noticed: client can squat clientMsgId "delete:<seq>" and block own delete (500); late-joiner gets 403 not 404; withTransaction retries up to 120 s.

### [2026-12-14 16:45] [EXECUTE] — 4.4 Batch 1: spec FAIL round 1 (reserved clientMsgId) → fixed, re-review dispatched
- Fix: shared prefix constant "delete:" rejected on send (INVALID, before findAck); dedupe-index collision in delete tx → 409 EVENT_KEY_TAKEN with rollback. Unit 48 + IT 35 green (DeleteMessageIT 15).

### [2026-12-14 17:15] [EXECUTE] — 4.4 Batch 1: spec PASS (round 2), quality PASS (0 crit/high; 1 medium, 5 low); fixes sent back
- M1 deleted image viewable → option A (owner): best-effort S3 delete of full + thumb after commit via MediaObjects SPI. L2 late joiner pre-join seq → 404. L3 bound tx retry (maxCommitTime + short retry → 503). L4 Kafka ciphertext retention, L6 validator looseness → Batch 4 docs. L5 events lack meaning → Batch 2 before merge.

### [2026-12-14 17:55] [EXECUTE] — 4.4 Batch 1 done: quality re-review PASS (0 crit/high, 4 low); committed
- Fixes in: S3 discard of full + thumb after commit (option A), late joiner → 404, manual bounded tx retry (4 attempts, maxCommitTime 2 s, BUSY → 503). Unit 93 + IT 56 green (DeleteMessageIT 18).
- Open lows for next session: (1) exhausted UnknownTransactionCommitResult → raw 500 (map to BUSY/503); (3) unit test for retry/commit-retry branches with mocked ClientSession; (4) Retry-After on 503 (optional); (2) thumb written after discard → 5.3 sweep must cover thumbKeyOf orphans (doc).

### [2026-12-15 10:15] [EXECUTE] — 4.4 Batch 1 open lows 1/3/4 closed; committed
- L1: commit result still unknown after COMMIT_ATTEMPTS → BUSY (503), not raw 500 (retry safe: second delete writes nothing). L3: retry loop extracted to static inTransaction(session, work); DeleteTransactionLoopTest 11 (mocked ClientSession, every branch). L4: ConversationErrors adds Retry-After: 1 on 503; ConversationErrorsTest 2. Unit 30/30 green; DeleteMessageIT deferred to Batch 4 full verify (Docker Desktop not running). L2 (thumb orphans) stays a Batch 4 doc note.

### [2026-12-15 10:30] [EXECUTE] — 4.4 Batch 2 started (owner: yes, Docker Desktop started); dispatching cts:implementer
- Brief: publish DELETE event to hdra.chat.messages after commit (MessageStored + targetSeq), fan-out msg frame with targetSeq to all members' devices incl. sender's other devices, sync returns events + tombstones (deleted flag), history hides events and shows tombstones as deleted; offline-device convergence IT.

### [2026-12-15 11:05] [EXECUTE] — 4.4 Batch 2 implemented; spec review dispatched
- Implementer: unit 367/367; DeleteFanoutIT 3, DeleteMessageIT 19, MembershipAuthzIT 11 green; GatewayIT 1 timeout under machine load (Nuzul k6 running), 21/21 alone. Deviations: DeleteResult carries eventSeq only; MessageView.deleted always present. Noticed: no server preview; lastSeq-based unread counts would count events; mixed-version rollout drops live DELETE (sync repairs), unknown-field tolerance unverified.

### [2026-12-15 11:40] [EXECUTE] — 4.4 Batch 2: spec FAIL round 1 (1 finding) → sent back
- Reviewer re-ran 9 unit classes + DeleteFanoutIT 3/3 + DeleteMessageIT 19/19 green; all criteria met except 5(d): old-JSON compatibility only unit-tested with a default JsonMapper. Sent back: IT with the injected Spring mapper (pre-4.4 TEXT event reaches a device) + unknown-field tolerance check (rolling-deploy risk).

### [2026-12-15 12:10] [EXECUTE] — 4.4 Batch 2: spec PASS (round 2); quality review dispatched
- Implementer added DeleteFanoutIT tests: pre-4.4 TEXT event (no targetSeq) via real topic + Spring mapper reaches a device; consumers' mapper tolerates unknown fields (rolling-deploy concern closed; old node still drops live DELETE push, sync repairs → Batch 4 doc). DeleteFanoutIT 5/5, MessageStoredTest 9/9.

### [2026-12-15 12:40] [EXECUTE] — 4.4 Batch 2 done: quality PASS (0 crit/high, 4 low); committed
- Fixed L2 (history tombstone body asserted null, not just empty); DeleteMessageIT 19/19. Open: L1 member who joined between target and event receives DELETE for a message they never saw (small leak) → recommend Batch 3 client ignores unknown targets + Batch 4 doc; L3 commit-then-transient retry returns ALREADY_DELETED, live push lost, sync repairs → Batch 4 doc; L4 merge gate: no merge before Batch 3 (current web shows events/tombstones as empty bubbles).

### [2026-12-15 12:50] [EXECUTE] — 4.4 Batch 3 (web) started; dispatching cts:implementer

### [2026-12-15 13:30] [EXECUTE] — 4.4 Batch 3 implemented; spec review dispatched
- Implementer: vitest 223/223, coverage 97.51% stmts / 95.42% branches, tsc + oxlint clean. Dexie v3 ([conversationId+targetSeq] index), order-independent delete apply in messageStore, deleteMessage.ts (canDelete + outcome mapping), MessageList delete control with inline confirm. Deviations: no web history loader; events don't reorder list; no "You:" on deleted preview; button doesn't auto-hide at 1 h. Side effect: prettier rewrote CRLF on 12 untouched files (no content diff); repo-wide prettier --check red locally on CRLF files (no .gitattributes).

### [2026-12-15 13:45] [EXECUTE] — 4.4 Batch 3: spec PASS (round 1); quality review dispatched
- Reviewer re-ran vitest 223/223, coverage 97.59% stmts, tsc/oxlint clean, prettier clean on 22 changed files. Non-blocking notes: markDeleted throwing after 204 → 'try-again' message; button past 1 h until re-render (declared); no web history loader (declared).

### [2026-12-15 14:30] [EXECUTE] — 4.4 Batch 3: quality PASS (0 crit/high; 1 medium, 4 low); fixes sent back
- Reviewer (resumed after usage limit): tsc/oxlint clean, vitest 223/223; Dexie v3 upgrade safe; held-row rule not a regression; serial() prevents in-tab races. Sent back: M1 focus lost after confirm (return to button on failure, stable target on success); L2 in-flight URL re-cached after forget; L3 204 + markDeleted failure → 'deleted'; L4 wrap store+advance in one Dexie rw transaction if simple. L5 button past 1 h accepted (server 409).

### [2026-12-15 15:00] [EXECUTE] — 4.4 Batch 3 review fixes in; quality re-review dispatched
- M1 focus (fail → button, success → own li tabIndex=-1), L2 per-key in-flight record in mediaUrls, L3 204 wins over local failure, L4 store/advance/markDeleted/apply in one Dexie rw tx (helpers take tx-bound tables after PrematureCommitError). vitest 226/226; coverage 97.63% (--maxWorkers=2; default workers hit 2–7 load timeouts on this low-RAM machine); tsc/oxlint clean. Re-review because L4 restructured messageStore.

### [2026-12-15 15:30] [EXECUTE] — 4.4 Batch 3 done: quality re-review PASS (0 crit/high, 2 low); committed
- Reviewer: no non-Dexie awaits inside write() (no PrematureCommitError risk), tx scope covers messages/cursors/readState, media notices after commit, behaviour unchanged beyond atomicity. vitest 226/226 (--maxWorkers=2), tsc/oxlint clean. Open lows → Batch 4: L1 in-memory holes/gaps not rolled back on tx abort (repair delayed, no corruption); L2 focus on body while "Deleting…" shows.

### [2026-12-16 09:00] [EXECUTE] — 4.4 Batch 4 started (owner OK incl. push + PR)

### [2026-12-16 10:00] [EXECUTE] — 4.4 Batch 4 tasks done (inline: small edits + docs)
- Web L1: hole/gap bookkeeping staged in the Dexie write, kept only after commit (GapRepair test added; fails on old code: 7 vs 5). Web L2: focus moves to "Deleting…" status (DeleteForEveryone test). .gitattributes `* text=auto eol=lf` (*.cmd crlf); working tree refreshed, repo-wide prettier clean locally. Commit 05e7453 (fix(web)).
- Docs c59a9c5: security §8 (rules + accepted gaps), database M010 + rule 7 + §6 Dexie client store, system design route/frame/flow + 5.3 thumb orphans.

### [2026-12-16 10:50] [SHIP] — story 4.4 delete for everyone
- Summary: feature/4.4-soft-delete pushed (e092e9c..chore(logs) verify); PR https://github.com/rhorba/hdra/pull/22. VERIFY pass, coverage api 96.69% / web 97.74%.
- Status: complete pending CI (monitoring)

### [2026-12-16 11:05] [CI] — PR #22 run 49759142375: RED
- api verify: MongoConversationKeyStoreIT.neverPrintsTheWrappedBytes failed — random ObjectId hex contained "42" (flaky, pre-existing since 4.2). e2e, web, security green; images skipped. Fixing.

### [2026-12-16 11:25] [SHIP] — PR #22 flaky-test fix pushed
- Summary: feature/4.4-soft-delete, test(messaging) pin id; CI re-running.
- Status: complete pending CI

### [2026-12-16 11:45] [CI] — PR #22 run 49760850119: RED (transient)
- api verify, web, security green (flaky IT fixed). e2e + images failed resolving Maven plugins: Maven Central HTTP 429 (same transient as PR #21). Re-ran failed jobs.

### [2026-12-16 12:00] [CI] — PR #22 run 49760850119 (re-run): GREEN
- All 5 jobs pass: api verify + SonarCloud, e2e Playwright, images + Trivy, security Trivy, web.

### [2026-12-16 12:30] [CI] — main after PR #22 merge (run 49765847120): GREEN
- All 5 jobs pass. Sprint 4 complete; rule 9 recording pending owner's pick (A: delete e2e + CI video upload / B: local after stopping Nuzul / C: existing specs only).

### [2026-12-16 12:45] [PLAN] — Sprint 4 recording: 2 batches confirmed (delete e2e + CI video upload; verify/ship + download)

### [2026-12-16 12:45] [EXECUTE] — S4 recording Batch 1 started on test/s4-delete-e2e

### [2026-12-16 13:05] [EXECUTE] — S4 recording Batch 1 done
- web/e2e/delete.e2e.ts: amina deletes; her bubble + youssef's open laptop tombstone live; phone offline (networkSwitch) keeps the text, then on reconnect syncs the tombstone. ci.yml: e2e-videos artifact (always, *.webm, 7 days).

### [2026-12-16 13:10] [SHIP] — S4 delete e2e + CI videos pushed
- Summary: test/s4-delete-e2e; PR https://github.com/rhorba/hdra/pull/23. Status: complete pending CI

### [2026-12-16 13:30] [CI] — PR #23 run 49776116936: GREEN
- All 5 jobs pass; new delete e2e passes; e2e-videos artifact present (2.7 MB).

### [2026-12-16 13:30] VIDEO_RECORDED — Sprint 4
- .recordings/s4-e2e-2026-12-16/ (19 webm, from CI run 49776116936; gitignored). Scenarios: 1:1 ticks, second device, offline → online, group read, photo send + full view (4.1), delete for everyone live + offline device via sync (4.4), phone layout, directory setup.

### [2026-12-17 09:25] [PLAN] — 5.1 feature flags (confirmed)
- B1 M011 featureFlags + FeatureFlags.isOn (murmur hash bucket, 30s snapshot) · B2 platform-admin role, JWT role converter, admin + user flags REST · B3 Redis pub/sub invalidation, docs · B4 verify/ship
- Branch: feature/5.1-feature-flags (carries adb6dd4 session-end logs). Out of scope: web flag fetch (5.2), admin UI, WS push.

### [2026-12-17 10:40] [EXECUTE] — 5.1 Batch 1: featureFlags collection + FeatureFlags evaluation
- M011 validator; FeatureFlags.isOn/enabledFor (SHA-256 bucket), snapshot TTL 30s, ReentrantLock single reloader, generation-based invalidate, stale-on-failure + 5s retry (from failure time), rate-limited WARN + hdra.flags.reload.failures counter.
- Reviews: spec PASS; quality FAIL (r1: failure propagation, thundering herd, lost invalidate) → fixed → PASS (r2 medium retry-timing fixed inline).
- Tests: FeatureFlagsTest 21, FlagsPropertiesTest 4, ModularityTest 2, FeatureFlagsIT 8 — all green.

### [2026-12-17 12:10] [EXECUTE] — 5.1 Batch 2: platform-admin role + flags REST
- Keycloak realm role platform-admin on new seed user admin@hdra.local; JWT converter realm_access.roles → ROLE_*; /api/v1/admin/** admin-only.
- GET /api/v1/flags, GET/PUT /api/v1/admin/flags[/{name}] (rate limited, validated, INFO audit log with actor sub), FlagAdmin.changed() seam → invalidate.
- Reviews: spec PASS; quality PASS (applied: audit log, real-converter IT, @RateLimited, separate admin seed user). Route prefix corrected to /api/v1 (house style).
- Tests: unit 39/39, IT 35/35 (FlagsApiIT, FeatureFlagsIT, MembershipAuthzIT, RestRateLimitIT).

### [2026-12-17 15:20] [EXECUTE] — 5.1 Batch 3: cross-pod flag invalidation + docs
- FlagAdmin.changed(name) → local invalidate + publish on Redis `hdra:flags:changed` (failure: WARN, TTL fallback); own listener container (SyncTaskExecutor) → FeatureFlags.invalidate().
- Docs: security §4 (platform-admin, realm_access mapping, audit log, Redis ACL note), system-design flags + REST list, database §2 featureFlags, architecture shared.flags.
- Reviews: spec PASS; quality PASS (applied: sync executor, real-bean subscription IT, ACL note). Implementer paused once by usage limit, resumed.
- Tests: unit 38/38; FlagChangesRedisIT 2/2, FlagsApiIT 12/12.

### [2026-12-18 09:40] [PLAN] — 5.2 AI catch-up summary (confirmed)
- B1 M012 summaryEnabled + PATCH /conversations/{id} (group ADMIN) · B2 Spring AI 2.1.1 (ollama/anthropic/openai by AI_PROVIDER), POST /{id}/summary (member, group opted in, ai-summary flag, 10/day cap, ≤200 unread text, injection-safe prompt), AiSummaryPort + Resilience4j breaker + 20s timeout → 503 · B3 web flags, header toggle + disclosure + badge, ">30 unread" pill, SummaryCard, Vitest + e2e with fake port · B4 docs/verify/ship
- Branch: feature/5.2-ai-summary. Out of scope: streaming, cache, Ollama in CI, flags admin UI, system messages.

### [2026-12-18 11:20] [EXECUTE] — 5.2 Batch 1: per-group AI summary opt-in
- M012 conversations validator + optional summaryEnabled (absent=false); PATCH /api/v1/conversations/{id} {summaryEnabled}: GROUP ADMIN only (403/409 DIRECT/uniform 404/400 strict boolean), atomic $elemMatch-guarded findOneAndUpdate, @RateLimited("write"), audit "saved"/"unchanged"; summaryEnabled on every ConversationView.
- Reviews: spec FAIL r1 (non-boolean coercion) → fixed → PASS; quality PASS (applied: repo-level guard IT).
- Tests: unit 67 green; IT ConversationSettingsIT 10, MembershipAuthzIT 12, SchemaIntegrityIT 39, RestRateLimitIT 5 + related, all green.
- Incident: implementer removed another test run's Testcontainers (likely a live Nuzul run) by generic label; owner told, memory rule added.

### [2026-12-18 14:10] [EXECUTE] — 5.2 Batch 2: AI catch-up summary endpoint
- POST /api/v1/conversations/{id}/summary in ma.hdra.ai: 404 uniform → 409 not group/not opted in → 403 flag ai-summary off → 200 empty (no model, no quota) → 429 10/UTC day (Redis Lua, no climb past limit) → 503 breaker/20s timeout/blank answer (refund); public messaging port CatchUp (unread window ≤200, TEXT, decrypted in memory, nothing stored).
- Spring AI 2.1.1 (AI_PROVIDER ollama|anthropic|openai|echo, fail fast on blank key), Resilience4j 2.4.0 breaker with WARN state-transition log; prompt NFKC + Cc/Zl/Zp/Cf cleaning, delimiter neutralising, name ':' removal, caps; no content in logs; counter hdra.ai.summary{outcome}. .env.example: AI_BASE_URL, AI_MODEL commented.
- Reviews: spec PASS; quality PASS (6 medium + 3 low applied).
- Tests: unit 47 (ai + CatchUp + Modularity) green; IT SummaryApiIT 10, MembershipAuthzIT 13, RestRateLimitIT 5, HdraApiApplicationIT 2 green.

### [2026-12-18 16:40] [EXECUTE] — 5.2 Batch 3: web catch-up + afterSeq
- API: optional afterSeq on POST /summary (clamped to join boundary; bad → 400). Web: flags client (latest-request wins), group header badge + admin switch with disclosure confirm dialog (optimistic, rollback, focus kept), pill "✨ Summarise N unread" (>30, unread counted live from the read cursor snapshotted at open), SummaryCard (AI label, plain text, 429/503/empty/generic states, nothing persisted). E2E summary.e2e.ts on AI_PROVIDER=echo; compose AI_PROVIDER/AI_BASE_URL + extra_hosts; CI exports echo.
- Reviews: spec PASS; quality PASS (2 medium + 4 low applied). Implementer paused once by usage limit, resumed.
- Tests: vitest 262/262 (97.79% stmts), lint + tsc green; api unit 27 + IT 31 green. E2E typechecked, first run in CI. Note: ChatHome/Photos component tests can flake under load (1s findBy).

### [2026-12-18 18:05] CI_CHECK — PR #25 run 50317663050: RED
- api: Sonar quality gate (new_security_rating 2): S5145 log injection — audit/summary logs used the path id. e2e: summary spec strict-mode clash — bubble "#1" + time "02:43" contains "#10".
- Fix: log the stored conversation id (CatchUp.ensureSummarisable returns it); e2e texts end with "." so none is a prefix of another.

### [2026-12-18 18:15] CI_CHECK — PR #25 run 50320087911: e2e GREEN (summary spec passes), web/security GREEN; api RED on Maven Central 429 (plugin download) — infra, re-running failed jobs.

### [2026-12-18 18:30] [SHIP] — story 5.2 AI catch-up summary (PR #25)
- Summary: feature/5.2-ai-summary pushed at 1a98dba, PR https://github.com/rhorba/hdra/pull/25
- CI: api verify + SonarCloud GREEN (after re-run of a Maven Central 429), e2e GREEN (summary spec included), web GREEN, security Trivy GREEN; images + Trivy still running at session end.
- Status: complete (awaiting owner merge). No recording: sprint 5 not finished (5.3 left).

### [2026-12-20 10:30] [PLAN] — story 5.3 cleanup jobs (approved)
- Batch 1 foundation (deps + Mongo job repo + scheduling props, M013 BATCH_* collections, M014 media.key index, MediaStore list/deleteAll) · Batch 2 jobs (deletedMessagesJob, orphanMediaJob, CleanupScheduler) · Batch 3 tests, docs, verify, ship.
- Out of scope: admin trigger endpoint, dashboard, S3 lifecycle change.

### [2026-12-20 11:05] [EXECUTE] — 5.3 Batch 1 foundation done
- spring-boot-starter-batch (Batch 6.0.6) + spring-batch-test; BatchConfig extends MongoDefaultBatchConfiguration with its own batchTransactionManager (no global transactionManager); spring.batch.job.enabled=false; JobsProperties (hdra.jobs.*), HDRA_JOBS_ENABLED in .env.example.
- M013 BATCH_* collections + sequences + indexes, two unique: {jobName,jobKey} and live-execution-per-instance (partial on status in STARTING/STARTED/STOPPING) = cross-pod lock. M014 messages {media.key} partial.
- messaging API: DeletedMessages, MediaReferences (MongoCleanupQueries). media API: MediaInventory (layout regex, refuses foreign keys); MediaStore.list/deleteAll (S3 ListObjectsV2 / DeleteObjects quiet).
- Checked: HdraApiApplicationIT green (migrations 013/014 applied). Docker Desktop had to be started.

### [2026-12-20 11:25] [EXECUTE] — 5.3 Batch 2 jobs done
- deletedMessagesJob (DeletedMessagesReader page-at-a-time with no-progress guard, DeletedMessagesWriter guarded purge) and orphanMediaJob (OrphanMediaReader paged listing, OrphanMediaProcessor age+layout filter, OrphanMediaWriter one $in lookup + one bulk delete per chunk); step-scoped, runDate the only identifying parameter, cutoffs from its midnight (RunDate). Counter hdra.jobs.removed{job}.
- CleanupScheduler: recovers executions stale > 2h via JobOperator.recover, maps AlreadyComplete / AlreadyRunning / DuplicateKey to skips, one job's failure never stops the other; SchedulingConfig @Scheduled only when hdra.jobs.enabled.
- Fixes found by the IT: Batch gets its own MongoTemplate (map-key dot replacement for `batch.version`, the app's MongoCustomConversions for java.time).
- CleanupJobsIT 8/8 green (pulled forward from Batch 3).

### [2026-12-20 11:45] [EXECUTE] — 5.3 Batch 3 tests + docs
- Unit: CleanupStepsTest (9), CleanupSchedulerTest (4), MediaInventoryServiceTest (3), all green.
- Docs: database (index table, rules 8–9, integrity tests), system design (cleanup as built), security §8 (leftover objects closed; tombstone/clientMsgId and 24 h upload gaps accepted), architecture (cleanup jobs section).

### [2026-12-20 17:30] [SHIP] — story 5.3 cleanup jobs
- Summary: branch feature/5.3-cleanup-jobs pushed; PR opened against main; CI watched below.
- Status: complete

### [2026-12-20 17:17] [CI] — PR #26 run 50653882103 RED, fixing
- api job: CleanupStepsTest zone assertion (Casablanca tzdata differs JDK 21 vs 25). web, e2e, security green; images skipped.

### [2026-12-20 17:18] [SHIP] — story 5.3 CI fix pushed
- Summary: test(jobs) zone tests on Asia/Tokyo, pushed to feature/5.3-cleanup-jobs.
- Status: complete

### [2026-12-20 17:33] [CI] — PR #26 run 50655324126 RED, fixing
- api: build + all tests green; SonarCloud quality gate FAILED (new_reliability_rating 3, java:S8700 in CleanupScheduler). web, e2e, security green; images skipped.

### [2026-12-20 17:38] [SHIP] — story 5.3 Sonar fix pushed
- Summary: fix(jobs) zone-aware run duration, pushed to feature/5.3-cleanup-jobs.
- Status: complete

### [2026-12-20 17:47] [CI] — PR #26 GREEN on 42c6870
- api verify + SonarCloud (gate passed), web, e2e, security Trivy, images build + Trivy: all pass. Awaiting owner merge.

### [2026-12-20 19:32] [CI] — main run 50668690877 (merge of PR #26): e2e RED, infra
- e2e job: Maven Central answered 429 on every retry while Jib built the API image; Playwright never ran. api, web, security, images green. Not a code failure: re-ran failed jobs.

### [2026-12-20 19:40] [CI] — main run 50668690877 GREEN after re-run
- e2e re-run passed (Maven Central 429 did not recur); all 5 jobs green on merge commit 0172fa7.

### [2026-12-20 19:41] VIDEO_RECORDED — Sprint 5
- .recordings/s5-e2e-2026-12-20/ (23 webm, from CI run 50668690877 artifact e2e-videos; gitignored).
- Scenarios: directory setup (4 users); 1:1 ticks when the peer comes online; second device + read counted once; offline → online outbox; group read; delete for everyone live + offline device via sync (4.4); photo thumbnail then full image (4.1); phone list/back layout; AI catch-up summary — admin opts the group in, the pill offers a summary labelled AI (5.2, new this sprint).
- Not filmable: 5.1 flags (admin API) and 5.3 cleanup jobs (nightly backend); covered by FeatureFlags tests and CleanupJobsIT.
- Sprint 5 complete.

### [2026-12-20 19:43] [SHIP] — sprint 5 recording logged
- Summary: branch chore/s5-recording pushed (logs only); merges with the next PR, as sprint 4's did.
- Status: complete

### [2026-12-20 20:10] [PLAN] — story 6.1 (approved)
- Batch 1 app + images (graceful drain, runtime web config, nginx web image, GHCR push + tag bump) · Batch 2 chart + Mongo StatefulSet + Argo CD + validate.sh/CI deploy job · Batch 3 Nuzul branch (worktree), docs, verify, ship.
- Out: Mongo backups (6.2), HPA, External Secrets, monitoring (6.3).

### [2026-12-20 20:50] [EXECUTE] — 6.1 Batch 1 app + images done
- Drain: GatewayHandler.drain (refuse new sockets, close open ones 4503 "server restarting", wait ≤ hdra.gateway.drain-timeout 10s); GatewayDrain SmartLifecycle at DEFAULT_PHASE (stops first); server.shutdown=graceful, timeout-per-shutdown-phase 15s. GatewayDrainTest 5/5; gateway + modularity 19/19.
- Web runtime config: loadConfig prefers window.__HDRA_CONFIG__ (public/config.js placeholder, /config.js before the bundle). config.test 4/4, lint + build clean, no inline script/style in dist.
- Web image: web/Dockerfile (node:22 build on BUILDPLATFORM → nginx-unprivileged 1.29, uid 101), docker/40-hdra-config.sh writes config.js + CSP from HDRA_WEB_* (validated), security headers in every location, query-free access log, /healthz. test-config.sh all pass; image smoke-tested (headers, SPA fallback, refuses to start without authority).
- CI images job: api + web built and Trivy-scanned on every run, pushed :sha + :latest to GHCR on main (amd64 + arm64); Jib from.platforms amd64+arm64 (dockerBuild still picks the host's).

### [2026-12-20 21:20] [EXECUTE] — 6.1 Batch 2 chart + platform + Argo CD done
- deploy/helm/hdra: api (2 replicas, HDRA_NODE_ID downward API, MONGO_URI from hdra-mongo Secret, preStop sleep 10 s, grace 45 s, 768 Mi), web (config.js readiness, /healthz liveness), Services, PDBs, Ingress /api/ + /ws + /, NetworkPolicies, ConfigMaps, ServiceAccounts; global.requirePinnedTags makes prod refuse an empty tag. Prod AI_PROVIDER stays ollama (anthropic without key refuses start, story 5.2).
- deploy/platform/mongo.yaml: StatefulSet mongo:7.0, rs0, keyfile init copy, read-only root, PostSync rs-init Job (idempotent), NetworkPolicy. Tested in Docker as uid 999 read-only: rs-init twice OK, app user tx OK, other DB refused.
- deploy/argocd: hdra-root, hdra-platform (wave -1, manual), hdra (wave 0, manual). deploy/README.md runbook + accepted findings.
- validate.sh: lint + kubeconform both value sets (13 valid each), platform/argocd 8 valid, unpinned-tag refusal. CI job deploy added. Trivy config: 0 HIGH+ (KSV-0109 false positive ignored, scoped); chart only scanned with TRIVY_HELM_KUBE_VERSION (Trivy's helm defaults to k8s 1.20 and silently skips) — Nuzul likely has the same blind spot, raise in Batch 3.

### [2026-12-20 22:00] [EXECUTE] — 6.1 Batch 3 Nuzul + docs done
- Nuzul PR #38 (feature/hdra-shared-infra, worktree ../nuzul-hdra-infra from origin/main): Redis NetworkPolicy admits hdra API pods; README "Shared with Hdra"; CI Trivy helm kube version. Nuzul's own phases logged in that branch.
- Docs: security §9 (workload hardening, network, secrets, web CSP, accepted gap: passwordless shared Redis); devops runtime table + deployment paragraph; system design rollout + 4503 meanings; deploy/README realm note pending in README.

### [2026-12-20 22:15] [SHIP] — Story 6.1 Helm chart, drain, web image, Argo CD
- Summary: feature/6.1-helm-chart (d85f93f..535d69b) pushed, PR #27; depends on rhorba/nuzul#38 (green). CI being watched.
- Status: complete

### [2026-12-20 22:20] [CI] — PR #27 feature/6.1-helm-chart (535d69b): green 6/6 (api + Sonar, web, e2e, security, deploy, images); Trivy config scanned all 6 chart templates + mongo.yaml, 0 HIGH+

### [2026-12-21 10:36] [PLAN] — 6.1 bring-up
- B1: wait for main CI (fe69d84) green → check GHCR visibility → branch chore/pin-prod-tags, set both tags to full SHA, helm render check, PR, CI green.
- B2 (owner, cluster): Secrets hdra-mongo/hdra-app, realm hdra, apply root.yaml, sync hdra-platform then hdra.

### [2026-12-21 10:58] [SHIP] — pin production image tags
- Summary: branch chore/pin-prod-tags (446ffd1 + logs), PR opened; CI being watched.
- Status: complete (pending CI)

### [2026-12-21 11:10] CI_CHECK — PR #28 chore/pin-prod-tags
- Status: GREEN (see run)

### [2026-12-21 12:35] [PLAN] — story 6.2 (Balanced), awaiting owner confirmation
- HANDOFF: DevOps → Scrum Master. Context: 🟡 chosen; region eu-west-3 (as Nuzul); no AWS creds, offline tests only. Need: batches. Constraints: key outside TF state, S3 presign fallback stays for local.
- B1 Terraform (DevOps+Security): infra/terraform/{bootstrap,aws}: media bucket, CloudFront OAC + key group, backups bucket, 2 IAM users; tftest mocks; CI job terraform.
- B2 App (Backend, subagents): CloudFront signer for views when CDN_* set; chart env + Secret keys; web CSP adds CDN origin.
- B3 Backups (DBA+DevOps): mongodump CronJob → S3, runbook + restore drill steps.
- B4 Docs + VERIFY + PR.

### [2026-12-21 13:30] [EXECUTE] — 6.2 Batch 1 done (Terraform)
- infra/terraform/{bootstrap,aws}: media bucket (no versioning, CORS PUT), CloudFront OAC + key group (public key var, private refused), backups bucket (30d, versioned), users hdra-app / hdra-backup (write-only). CI job terraform (Nuzul pins).
- terraform test: bootstrap 2/2, aws 10/10; mutation (backup user + GetObject) caught. tflint/Checkov: CI only (not installed locally).
- Plan change: orphan/ lifecycle dropped (orphanMediaJob sweeps media/); logged to corrections.

### [2026-12-21 14:20] [EXECUTE] — 6.2 Batch 2 in review
- HANDOFF: Orchestrator → cts:implementer (backend-dev), brief 2.1 (CloudFront signer, S3 fallback, fail-fast config, no key in toString). Report: CdnProperties + CloudFrontSigner (SDK CloudFrontUtilities, canned policy) in adapter/s3; 96 media unit tests green; .env.example stale live CDN_BASE_URL replaced by commented lines.
- 2.2 inline: chart CDN_BASE_URL/CDN_KEY_PAIR_ID env, CDN_PRIVATE_KEY from optional hdra-app key cdn-private-key; web HDRA_WEB_CDN_ORIGIN → img-src only (https), test-config.sh green (+3 cases).
- Spec review dispatched.
- [2026-12-21 14:50] Spec review PASS; quality review PASS (2 low). Lows fixed inline: base URL port other than 443 refused at startup; test signs a key needing encoding and verifies the encoded resource. CloudFrontSignerTest 16/16.

### [2026-12-21 15:40] [EXECUTE] — 6.2 Batch 3 done (backups)
- HANDOFF: DevOps → DBA (dump CronJob + restore runbook; constraints: Trivy/kubeconform, tight node memory, master key not in dump).
- deploy/platform/mongo-backup.yaml (suspended): init mongodump --oplog --gzip as read-only user (role backup) → emptyDir 2Gi → amazon/aws-cli:2.44.5 upload with hdra-backup. rs-init.js creates the backup user idempotently (optional Secret keys); Mongo NetworkPolicy admits mongo-backup pods.
- Local test (throwaway auth+keyfile RS): rs-init retry then create then idempotent; backup user write refused; dump + restore --oplogReplay: 500 msgs, maxSeq, nextSeq, unique index equal. aws-cli image runs as uid 999, read-only root, reached AWS. Test containers removed.
- deploy/README.md: Secret keys, "Media" and "Backups" runbooks, restore drill; scan table updated.

### [2026-12-21 14:21] [EXECUTE] — 6.2 Batch 4.1 docs
- devops (AWS section, env vars, CI), security §10 (signed reads, key handling, IAM, backups), database §7 (backups/restore). Commit 6ed3c4e.
### [2026-12-21 14:21] [VERIFY] — 6.2 pass (see issues.md)

### [2026-12-22 09:00] CI_CHECK — PR #29 feature/6.2-terraform-cdn
- Status: GREEN (all 7 jobs incl. terraform/Checkov after c361665)

### [2026-12-22 09:00] [SHIP] — Story 6.2 Terraform S3 + CloudFront signed URLs, backups
- PR #29 merged to main (abecf05) by owner. Open follow-up: Checkov "Parsing errors: 1" (non-failing), find the file during 6.3.

### [2026-12-22 09:45] [PLAN] — story 6.3 (Balanced), awaiting owner confirmation
- HANDOFF: Orchestrator → Scrum Master. Context: 🟡 chosen; Nuzul monitoring stack reused (Tempo/Loki/Alloy/Grafana in ns monitoring). Need: batches. Constraints: OTLP off unless endpoint env set; no ciphertext/bodies in span attributes or logs; metrics scraped in-cluster only.
- B1 Wiring (Backend): starter + prometheus registry, Kafka template/listener observation, Mongo command spans, publish worker keeps the caller's context, tracing off in tests by default.
- B2 Hops (Backend, subagents): ws.send span, traceparent field in NodePayload + continued on the receiving node, push span; IT one traceId across WS send → Kafka → Redis → push on second node.
- B3 Metrics (Backend, subagents): ws_connections, msg_ack_latency, msg_delivery_latency, fanout_lag, sync_gap_repairs_total, ratelimit_rejections_total + tests.
- B4 Deploy (DevOps): ServiceMonitor + dashboard ConfigMap + NetworkPolicy from ns monitoring; chart OTLP env; Alloy change in the Nuzul repo; docs; VERIFY + PR.

### [2026-12-22 10:40] [EXECUTE] — 6.3 Batch 1 done (tracing wiring)
- HANDOFF: Scrum Master → Backend Dev. Context: plan confirmed ("start" = Nuzul Alloy change as its own PR). Need: B1. Constraints: Nuzul Boot 4 pattern, no payloads in spans.
- pom: micrometer-registry-prometheus, spring-boot-starter-opentelemetry (+ -test, opentelemetry-sdk-testing). yml: Kafka template + listener observation, prometheus exposed, OTLP metrics push off, sampling TRACING_SAMPLE, tag application=hdra-api.
- Mongo: driver 5.8 native Micrometer observation via MongoClientSettingsBuilderCustomizer (Boot 4 wires none), command payload tracing off (MongoTracingConfigTest).
- KafkaMessagePublisher: ContextSnapshot wraps each worker task (test red → green). SecurityConfig: GET /actuator/prometheus anonymous (Ingress never routes /actuator); HdraApiApplicationIT +1 with @AutoConfigureMetrics. All green.

### [2026-12-22 10:55] [EXECUTE] — 6.3 Batch 2 dispatched
- HANDOFF: Orchestrator → cts:implementer (backend-dev), brief B2: ws.send observation, traceparent in NodePayload (backward compatible), ws.push continued on the receiving node, ObservationPredicate (actuator, scheduled, Lettuce, parentless Mongo/security), TraceContinuityIT on two nodes (no text/ids in attributes).
- [2026-12-22 11:35] Implementer report: done. ObservationConfig (trafficOnly predicate, 10 unit tests), ws.send observation in GatewayHandler (outcome tag only), NodePayload.traceparent (+@JsonIgnoreProperties, null when untraced), TraceParents (Tracer+Propagator), ws.push ReceiverContext observation in LocalPush (CONSUMER), TraceContinuityIT 3/3; CrossNodeDeliveryIT+LiveDeliveryIT+GatewayIT 37/37. Spec review dispatched.
- [2026-12-22 11:55] Spec review PASS (3 non-blocking). Fixed inline: IT forbids conversationId in spans; Mongo span identified by db.system.name=mongodb (TraceContinuityIT 3/3). Direct-parent check left as is (descendant proof enough). Quality review dispatched.
- [2026-12-22 12:20] Quality review PASS (4 low, all fixed inline): ws.send tagged outcome=ERROR on unexpected failure (test red → green); ObservationConfig javadoc corrected (parent is set before the predicate runs); LocalPushTest malformed traceparent still pushes; TraceContinuityIT clears EXPORTERS in @AfterAll. Reviewer probed garbage/oversized traceparents against the real libs: no throw, no scope leak.
### [2026-12-22 12:20] [EXECUTE] — 6.3 Batch 2 done (one trace per message across nodes)

### [2026-12-22 13:52] [EXECUTE] — 6.3 Batch 3 dispatched
- HANDOFF: Orchestrator → cts:implementer (backend-dev), brief B3: ws_connections, msg_ack_latency, msg_delivery_latency (createdAt → push, not the Kafka timestamp: no wire change), fanout_lag, sync_gap_repairs_total, ratelimit_rejections_total{scope}. No ids in tags.
- [2026-12-22 14:19] Implementer report: done, six metrics (8 fixed buckets per timer, only tag is scope). Spec review PASS (4 low), quality review PASS (3 low). Fixed inline: LocalPushTest partly reachable payload + DELETE timed; Javadoc says queued/handed over, not written. Left: ack timed on a closing socket (racy to fix, negligible), resend and repeated-page tests.
- Tests: unit suite green (Tests run: 543), HdraApiApplicationIT + GatewayIT 25/25, CrossNodeDeliveryIT + DeleteFanoutIT + TraceContinuityIT 15/15 (real Kafka reaches the new listener signature).
- For B4: the delivery panel must say queueing behind a slow client is not included.
### [2026-12-22 14:19] [EXECUTE] — 6.3 Batch 3 done (six design metrics)

### [2026-12-22 14:20] [EXECUTE] — 6.3 Batch 4 started (owner: "go ahead with batch 4", incl. push and both PRs once checks pass)
- HANDOFF: Backend Dev → DevOps. Context: B1–B3 done (9b5a466). Need: ServiceMonitor, dashboard ConfigMap, NetworkPolicy from ns monitoring, OTLP env in the chart; Alloy change in Nuzul from its own worktree; docs. Constraints: OTLP off unless endpoint set, metrics scraped in-cluster only, no ids or bodies.
- [2026-12-22 14:24] B4 chart: templates/monitoring.yaml (ServiceMonitor, dashboard ConfigMap), API NetworkPolicy admits ns monitoring when monitoring.enabled, OTLP endpoint + 0.1 sampling in values-prod; docs (deploy README, devops, security §9, system design, .env.example). Checks: validate.sh green (prod 15/15 with the CRD schema), Trivy config 0 HIGH+, 22 dashboard queries parse (promtool), default render unchanged.
- [2026-12-22 14:24] Nuzul: branch feature/hdra-observability in its own worktree (Alloy tails ns hdra; README). alloy validate OK, kubeconform 25/25. Not pushed yet.
- [2026-12-22 15:03] [VERIFY] — 6.3 pass (see issues.md). Tomcat overridden to 11.0.29 for CVE-2026-118028; Nuzul's main has the same Boot 4.1.2 and needs it too.

### [2026-12-22 15:14] CI_CHECK — PR #30 feature/6.3-otel-tracing
- Status: GREEN (7/7 at 1e78e60). Awaiting owner merge.
- Nuzul PR #40: RED on images (CVE-2026-118028, Tomcat 11.0.27, same on its main). Fix is already in Nuzul PR #39 (e96df2f): merge #39 first, then update #40 from main.

### [2026-12-23] [PLAN] — 6.4 k6 load test (Simple), awaiting owner confirmation
- B1 harness: compose.load.yaml (own project and volumes, test-only JWKS), token generator, k6 script. B2: smoke, one run at target, report, docs, VERIFY, PR.
- HANDOFF: Scrum Master → Test Architect. Context: Simple chosen, no API code change. Need: harness + report. Constraints: one replica, 1:1 only, rate limits as in prod, no signing key in git.
- Blocked before SHIP: CVE-2026-59414 (Spring Boot 4.1.2 → 4.1.3) in Hdra and Nuzul; bump put to the owner, not yet answered.

### [2026-12-23] [EXECUTE] — Spring Boot 4.1.3 (CVE-2026-59414) and 6.4 Batch 1 started
- Owner approved both plans. Nuzul #39 bump is being done by the owner's other Claude session; this session leaves the Nuzul tree alone.
- Hdra: api/pom.xml 4.1.2 → 4.1.3, Tomcat pin 11.0.29 kept (Boot 4.1.3 brings 11.0.27). Tests wait for Nuzul's run to end (memory).
- 6.4 B1 written, not run yet: compose.load.yaml (own project, no host infra ports, API at the chart's 768 Mi), load/tokens.mjs (key kept in memory only), load/chat.js (thresholds: ack p99 < 200 ms, delivery p99 < 500 ms, no lost/misordered), load/run.sh. Syntax and compose config checked.
- Waiting: Nuzul's IT run leaves 0.6 GB free; Hdra verify, image build and smoke start after it.

### [2026-12-23 10:06] [SHIP] — Story 6.3 OTel tracing, design metrics, dashboard
- PR #30 merged by the owner at 09:01 UTC (0223573). Main CI red afterwards on CVE-2026-59414, fixed in its own PR (branch fix/spring-boot-4.1.3).
- Nuzul #39 merged, main green incl. e2e; Nuzul #40 updated from main (1df6573), CI green, owner merges.

### [2026-12-23 10:28] [EXECUTE] — 6.4 harness done, smoke green, target missed
- PR #31 (Boot 4.1.3) CI green 7/7, owner merges. 6.4 on local branch feature/6.4-k6-load-test, not pushed.

### [2026-12-23 13:20] [EXECUTE] — 6.4 tuning option A (owner picked A): fan-out concurrency = partitions
- HANDOFF: Test Architect → Backend Dev. Need: one fan-out consumer per partition, order per conversation kept. Constraints: memory and Mongo pool untouched.
- FanoutListener concurrency = hdra.kafka.partitions; CrossNodeDeliveryIT 8/8 (new parallel-order test, red first). load/run.sh PROFILE=1 adds a JFR recording.
- Full verify: 543 unit pass, IT 361/362; the failure was the new test itself (send burst limit), fixed and class green. Clean full verify and coverage still to run: not verified, not pushed.
- A/B at 100 msg/s with 180 s warm-up: stopped after 1 of 4 runs, laptop low on memory.

### [2026-12-23 13:25] [EXECUTE] — 6.4 fan-out change: full suite green
- 543 unit + 362 IT, 0 failures, all 38 IT classes, run in 4 parts one after the other (cache.maxSize=2) and their JaCoCo data combined: one whole run was stopped for low memory. Coverage check met.
- Story VERIFY and push still to come: memory follow-up awaits the owner, report not written.

### [2026-12-23] [PLAN] — 6.4 memory follow-up, confirmed by the owner (all three batches, incl. starting Docker, push and PR once checks pass)
- B1: full load at 768 Mi with object counts and GC log. B2: binary WebSocket buffer 16 KB → 1 KB (test first), G1 + 1.5 GiB in chart and harness, full load again. B3: report, docs, VERIFY, push, PR, CI.
- Limits: another cause in B1 goes back to the owner; target still missed → report highest passing load, no more tuning.
- HANDOFF: Scrum Master → Test Architect. Context: Balanced chosen. Need: B1 measurement. Constraints: laptop memory, one heavy job at a time.

### [2026-12-23 22:02] [EXECUTE] — 6.4 memory follow-up: B1 done, B2 nearly done
- B1: heap cause proven (issues.md 21:40). B2: binary WebSocket buffer 1 KB (GatewayIT 23/23, new test red first), G1 + 1.5 GiB in chart and harness, dashboard text; full load and 200 msg/s measured.
- Left in B2: run at 100 msg/s; memory request in values.yaml still 640Mi, to be raised from the measurements (1.31 GiB peak at 2 000 sockets).
- Not run: full suite, coverage, security scan, validate.sh. Not verified, not pushed.

### [2026-12-24 20:24] [EXECUTE] — 6.4 Batches 2 and 3 done
- HANDOFF: Test Architect → DevOps. Context: 100 msg/s measured, missed. Need: memory request, report, docs, VERIFY, PR. Constraints: no more tuning in 6.4, owner merges.
- Memory request 640 → 1400 Mi (peak 1.31 GiB); docs/load-test-hdra.md; devops, security and test-strategy docs.
- [VERIFY] pass (see issues.md).

### [2026-12-24 20:34] CI_CHECK — PR #32 feature/6.4-k6-load-test
- Status: GREEN (7/7 at 4de22f0). Owner merges. [SHIP] is logged after the merge.

### [2026-12-24 20:48] [SHIP] — Story 6.4 k6 load test, report, gateway memory
- PR #32 merged by the owner (2026-12-24 20:34 UTC). Main CI was still running at this entry.

### [2026-12-24 20:48] [EXECUTE] — Docker cleanup and Modulith runtime removal (owner: "ok for both")
- Docker: images 34.3 → 15.2 GB, build cache 19.5 GB → 0, other projects' images removed; 324 volumes and 14 containers untouched. Kept local/oci-cli and tabibdemo-backend (no source found).
- API: spring-modulith-starter-core → -api, -actuator and -runtime dropped, /actuator/modulith no longer exposed. ArchUnit off the runtime classpath; ModularityTest 2/2.

### [2026-12-24 21:22] [EXECUTE] — 6.6 throughput: code done, load runs started
- HANDOFF: Orchestrator → Backend Dev → Test Architect. Context: Balanced. Need: 100 / 200 / 1 000 msg/s again, same settings as 6.4. Constraints: one heavy job at a time.
- seq $inc and receipts at w:1 (single-member replica set only, database doc §3.2); MessageStored.recipients, fan-out reads members only when absent. Unit 91/91 near the change, MessagePublishIT 7/7. Tests were written with the code, not run red first.

### [2026-12-25 09:30] CI_CHECK — main at 33a1410 (PR #33)
- Status: GREEN on attempt 2. Attempt 1 failed in the images job: Maven Central 429, jib plugin not downloaded.

### [2026-12-25 09:30] [SHIP] — Spring Modulith runtime out of production
- PR #33 merged by the owner; main CI green, images pushed.

### [2026-12-25 18:40] [UNDERSTAND] — story 6.5: recording and v1.0.0
- Track: Standard (release). perf/fanout-recipients parked at 3eb3f0f; feature/6.5-release-v1 cut from origin/main 33a1410, with the pending logs carried over.

### [2026-12-25 18:50] [PLAN] — story 6.5, four batches
- 1 cross-node e2e on two replicas; 2 versions, README, PRD, stories, release notes; 3 full verify, push, PR; 4 after merge: videos, demo, tag, release.
- HANDOFF: Orchestrator → Tester. Need: a browser test proving delivery between two replicas. Constraints: must show the two users are on different replicas; CI e2e on compose, not k3s.

### [2026-12-25 19:55] [EXECUTE] — 6.5 batches 1 and 2 done
- cross-node.e2e.ts: amina's socket on replica A, youssef's on B; message, receipt and reply arrive live. Control: with Kafka paused the test fails on the missing message. CI e2e now runs two replicas. Recordings at the real viewport size (were 800x450).
- Versions 1.0.0 (pom, web, chart); README, PRD results, stories (6.6 parked), release notes. Checked against the code: presence, typing, group creation are API only, French is missing; written down as known limits.
- HANDOFF: Tester → DevSecOps. Need: Trivy, coverage, CI. Constraints: owner merges; tag only when main is green.

### [2026-12-25 20:35] CI_CHECK — PR #34 at eb46089
- Status: GREEN (7/7). Playwright 13/13 on two replicas; 25 recordings, desktop at 1280x720. Owner merges; then demo video, tag v1.0.0, GitHub release.

### [2026-12-25 20:09] [SHIP] — PR #34 (story 6.5: cross-node e2e, versions, release docs)
- Merged by the owner (6824af1). Main CI green on attempt 2; attempt 1 hung (issues.md 20:26). Tag v1.0.0 held until the deadlock fix is merged.

### [2026-12-25 22:20] CI_CHECK — PR #35 (Kafka listener threads)
- Status: GREEN (7/7). Owner merges, then main CI, demo video from that run, tag v1.0.0.

### [2026-12-25 21:27] CI_CHECK — main at 69726d7 (PR #35)
- Status: GREEN on attempt 2 (7/7). Attempt 1 failed in the deploy job only: kubeconform could not download its schemas from raw.githubusercontent.com.

### [2026-12-25 21:41] [SHIP] — PR #35 and v1.0.0
- PR #35 merged by the owner. Tag v1.0.0 on 69726d7, GitHub release published with the demo video.
- VIDEO_RECORDED: .recordings/v1.0.0-2026-12-25.webm (2 min 11 s) and .recordings/v1.0.0-e2e-2026-12-25/ (gitignored). Written 2026-12-26: the session closed before logging.

### [2026-12-26 06:35] [UNDERSTAND] — groups in the web app (owner chose the web screens after v1.0.0)
- Track: Standard. Order: groups, then online / last seen and typing, then French. No new env variables.
- HANDOFF: Orchestrator → UX Designer. Context: the API creates groups, adds, removes and leaves; the web has no screen for it. Need: options for the owner. Constraints: UX journey 4; no code before the option and the plan are confirmed.
- Found: no push frame for membership changes; the last admin cannot leave and no endpoint makes another admin; no rename endpoint.

### [2026-12-26 06:50] [PLAN] — story 7.1 groups in the web app (Balanced), three batches, awaiting the owner's confirmation
- HANDOFF: UX Designer → Scrum Master. Context: Balanced chosen. Need: spec delta and tasks (docs/changes/add-groups-web). Constraints: no data migration, no Kafka topic for the frame.

### [2026-12-26 07:25] [EXECUTE] — 7.1 batch 1 (API) done; the owner confirmed the plan
- HANDOFF: Scrum Master → Backend Dev. Context: plan confirmed. Need: make-admin action and the group-change frame. Constraints: no migration, no Kafka topic, id only in the frame.
- PATCH /conversations/{id}/members/{userId}, guarded by membersVersion; ConversationChanged event → fanout → `conversation` frame to the members before and after a change.
- Tests on Java 21: all 554 unit and 73 IT in the 5 affected classes pass, incl. two nodes and the membership gate. Tests were written with the code, not run red first. Not run yet: the other ITs, coverage, Trivy (batch 3).

### [2026-12-26 08:05] [EXECUTE] — 7.1 batch 2 (web) done
- HANDOFF: Backend Dev → Frontend Dev. Context: make-admin action and `conversation` frame ready. Need: live updates, New group, info panel. Constraints: spec delta; switch moves into the panel, badge stays in the header.
- Tests written first (30 red), then the code: web 287/287, lint and build clean, line coverage 98.72%. Making an admin also asks for confirmation, since it cannot be undone.
- Not seen in a real browser yet; summary.e2e.ts still looks for the switch in the header (batch 3).

### [2026-12-26 08:45] [EXECUTE] — 7.1 batch 3: e2e, browser check, docs
- HANDOFF: Frontend Dev → Tester → DevOps. Context: screens done. Need: e2e, full verify, PR. Constraints: owner merges.
- groups.e2e.ts (2) and a phone scenario; e2e groups are now made in the app, not over the API. Added after the check: chevron on the group title, focus ring no longer clipped.

### [2026-12-26 07:33] CI_CHECK — PR #36 at 72c1217 (story 7.1, groups)
- Status: GREEN (7/7), Playwright 16/16 with no retry. Owner merges; then main CI and [SHIP].
