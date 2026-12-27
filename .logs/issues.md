# Issue Log
<!-- Tracks bugs, errors, blockers with status -->
<!-- Format: ### [YYYY-MM-DD HH:MM] BUG/BLOCKER/ERROR — Title -->


### [2026-11-30] [EXECUTE] — MinIO images unavailable
- minio/minio (Docker Hub), quay.io/minio/minio, bitnami/minio all fail to pull. Story 0.2 MinIO removed; pick S3-compatible replacement before Sprint 4.1.
- Status: open (deferred)

### [2026-11-30 20:00] [VERIFY] — Sprint 0 foundation (stories 0.1–0.3)
- Tests: 5 passed / 0 failed (api: ModularityTest 2, HdraApiApplicationIT 2 on Testcontainers; web: App shell 1)
- Lint/format: Spotless ✅, oxlint + Prettier ✅ · web build ✅ · compose: 4 infra healthy + 2 app replicas UP, 401 without token
- Security: Trivy fs (vuln+secret, HIGH/CRITICAL) found 3 HIGH in kafka-clients codecs (lz4-java 1.11.2, snappy-java 1.1.10.7) → pinned 1.11.4 / 1.1.10.9 → re-scan clean, 0 secrets
- Status: pass

### [2026-11-30 20:52] [SHIP] — CI red on PR #1 (run 46499405143)
- api + security jobs: `./mvnw: Permission denied` (committed from Windows without the executable bit). Fix: git update-index --chmod=+x api/mvnw.
- Status: fixed, re-pushing

### [2026-11-30 22:30] [VERIFY] — Story 1.1 Mongo migrations (runner + validators + indexes)
- Tests: 30 passed / 0 failed (ModularityTest 2, HdraApiApplicationIT 2, MigrationRunnerIT 8, SchemaIntegrityIT 18)
- Security: pass — Trivy fs clean (0 HIGH/CRITICAL, 0 secrets); schemas/index specs are constants, no user input; logs carry migration ids only
- Status: pass

### [2026-12-01 00:25] [VERIFY] — Story 1.2 conversations REST
- Tests: 63 passed / 0 failed (ConversationsApiIT 17, ConversationMembersApiIT 18, SchemaIntegrityIT 18, MigrationRunnerIT 8, HdraApiApplicationIT 2) + ModularityTest 2
- Security: pass — Trivy fs (vuln+secret, HIGH/CRITICAL) clean incl. new starter-validation; authz review: non-member 404 (no existence leak), ADMIN check before any write, user ids pattern-validated, ids passed to pipeline as $literal, list sizes bounded (256), limit 1–100.
- Status: pass

### [2026-12-01 09:40] [VERIFY] — ADR-8 SeaweedFS docs + Sonar S2699 fix in ModularityTest
- Tests: 63 passed / 0 failed (ModularityTest now asserts verify() and that PlantUML docs were written)
- Security: pass — no dependency or main-code change; .env.example holds local placeholder S3 creds only
- Status: pass

### [2026-12-01 11:40] [VERIFY] — Story 0.4 WebSocket spike through Traefik on k3s
- Tests: 2 passed / 0 failed (10-min 25 s ping test; 600 s idle test) + smoke 5/5
- Security: pass — spike pod non-root/read-only/caps dropped, no secrets, self-signed TLS only, namespace deleted; SSH rule still /32 owner-only
- Status: pass

### [2026-12-02 16:30] [VERIFY] — Story 1.3 WebSocket gateway
- Tests: unit 23 passed / 0 failed; IT 76 passed / 0 failed (GatewayIT 13/13); ModularityTest green.
- Security: pass. cts:quality-reviewer found no critical/high. Fixed in branch: remove-on-cancel timers (M1), decoder outage → 4503 + WARN (M2), SessionLimitExceededException caught (L3), deadline close marks the connection closed before auth can register it (L4), rejected tokens logged at DEBUG (L5a). Tokens never logged (Auth.toString redacts).
- Spec: cts:spec-reviewer PASS on 2nd round (added INVALID-after-auth IT, deterministic reconnect IT).
- Caught during verify: ServletServerContainerFactoryBean broke MockMvc ITs → limits applied via ServletContextAware; 12 KB IT proves the 16 KB limit is live. Tomcat client rejects close 1013 → custom 4503.
- Status: pass

### [2026-12-02 17:10] [VERIFY] — 1.3 Sonar fix: ReentrantLock instead of synchronized(conn)
- CI red on PR #6: SonarCloud gate, new_reliability_rating C (3× java:S2445 sync on a parameter). Tests had passed in CI.
- Fix: per-connection ReentrantLock (also avoids virtual-thread pinning on Java 21). Local verify: unit 23/23, IT 76/76, coverage gate met.
- Security: unchanged. Status: pass

### [2026-12-02 18:40] [VERIFY] — Story 1.4 send
- Tests: unit 45 passed / 0 failed; IT 90 passed / 0 failed (SeqOrderingIT, DedupeIT release gates green; MessageSenderIT 6; GatewayIT 17); ModularityTest green.
- Spec: cts:spec-reviewer PASS on round 3 after owner decisions (blank bodies rejected, UNAVAILABLE kept, AAD kept); fixed malformed-id → NOT_MEMBER (pattern + size caps removed from the frame).
- Security: cts:quality-reviewer PASS on round 2. Fixed: H1 upper-case id sealed with an AAD no reader could rebuild (canonical hex once); M2 majority read for dedupe acks; M3/L6 reconnect reset the bucket (sweep only full buckets); M4 timing-sensitive IT (configurable refill, per-user check); M5 MAJORITY wtimeout 5 s; new M: brief majority re-read on duplicate key. No bodies/tokens in logs; key never echoed.
- Noted: MigrationRunnerIT lock-timeout flake (2 s) seen once, pre-existing, passed on rerun.
- Status: pass

### [2026-12-02 19:05] [VERIFY] — 1.4 Sonar fix: byte[] records (S6218)
- CI red on PR #7: Sonar gate new_reliability_rating C (2× java:S6218 on Message, BodyCipher.Sealed). Tests had passed in CI.
- Fix: content-based equals/hashCode, toString shows ciphertext length only; MessageTest added. Local verify: unit 47/47, IT 90/90, coverage gate met.
- Security: unchanged. Status: pass

### [2026-12-06 11:40] [VERIFY] — Story 1.5 history (joinedSeq cutoff)
- Tests: unit 51 passed / 0 failed; IT 125 passed / 0 failed (HistoryApiIT 20, M005BackfillJoinedSeqIT 6, SchemaIntegrityIT 23, ConversationMembersApiIT 22; SeqOrderingIT + DedupeIT release gates green); ModularityTest green.
- Spec: cts:spec-reviewer FAIL round 1 (no log test; short/missing bodies → 500) → fixed 8d97304 → PASS round 2.
- Security: cts:quality-reviewer PASS (no critical/high). Fixed: M1 unrequired joinedSeq let a member added by an old node read all history → M006 now requires it (owner); L keyVersion Int64 ClassCastException; L web view decoupled from application records. Backlogged (owner): NewMember type, send-vs-add race IT. No plaintext/ciphertext in logs, toString or ProblemDetail; $literal keeps user ids out of expressions; non-member = unknown = 404.
- Status: pass

### [2026-12-06 12:30] [VERIFY] — 1.5 Sonar fix: overflow-prone comparator (S9354)
- CI red on PR #8: Sonar gate new_reliability_rating C (java:S9354, test code). Tests had passed in CI.
- Fix: Comparator.reverseOrder() in HistoryApiIT. Local: HistoryApiIT 20/20; no main-code change since the 11:40 verify (unit 51/51, IT 125/125, coverage 95.7 %).
- Security: unchanged. Status: pass

### [2026-12-06 18:30] [VERIFY] — Story 2.1 Kafka fan-out + Redis node channels
- Tests: unit 67 passed / 0 failed; IT 144 passed / 0 failed (CrossNodeDeliveryIT release gate 3/3 incl. one-clock 1 s gate and redelivery-after-join; LiveDeliveryIT 9; GatewayRedisDownIT 2; MessagePublishIT 5; SeqOrderingIT + DedupeIT green); ModularityTest green. Gate test repeated 3× green earlier.
- Spec: cts:spec-reviewer FAIL r1 (untested criteria, loose gate clock) → fixed ec976ca → r2 PASS on owner approval of queue/max.block.ms/topic auto-create.
- Security/quality: cts:quality-reviewer FAIL r1 → fixed 83eac38: H fan-out ignored joinedSeq (late member got pre-join msg live) → recipientsOf(conv, seq) filters joinedSeq < seq (mutation-checked); M node channel thread-per-message reordering → single worker; M hung Redis stalled auth/pong 60 s → timeout 1 s + answer before route write; M per-member round trips → pipelined HGETALL. r2 PASS + M one stuck socket froze the node channel → SerialSender per socket (cb0261a). r3 PASS + M backlog close blocked caller → close once off-thread, drop after close. No plaintext in Kafka/Redis/logs/toString; userId from JWT, deviceId only as hash field/Lua ARGV.
- Status: pass

### [2026-12-07 16:30] [VERIFY] — Story 2.2 receipts
- Tests: full api verify 78 unit + 157 IT passed, 0 failed (before review fixes); after fixes, ReceiptServiceTest 4, ModularityTest 2, CrossNodeDeliveryIT 5, GatewayIT 19, LiveDeliveryIT 9 all green.
- Security: pass — new logs carry exception class names only; no reply to any receipt, so a non-member, unknown or malformed id cannot be told apart (GatewayIT covers all three); kind/upToSeq Bean-Validated.
- Review (cts:quality-reviewer): PASS, no critical/high. Fixed: M1 fan-out moved off the socket's inbound thread (virtual thread, failures logged); L2 protocol doc says clients apply receipts with max(); L5 GatewayIT asserts stored cursors and covers a real non-member conversation; L6 Javadoc wraps. Deferred: L3 (joinedSeq not checked on the cursor write, harmless), L4 (NodePayload cross-version unit test).
- Mutation: origin-device skip removed → CrossNodeDeliveryIT fails.
- Status: pass

### [2026-12-07] [REVIEW] — Story 2.3 quality review round 1: FAIL (1 high)
- H1 typing flood: fresh conversation ids bypassed the throttle and each spawned a virtual thread doing a Mongo read (unbounded concurrency; 16 KB ids bloat the throttle map). Fixed: only ObjectId-shaped ids reach the throttle; membership read on the socket thread (one in flight per socket, like receipts); only the Redis push goes to a virtual thread. TypingRelayTest.
- M2 HLEN may count expired-but-unreclaimed route fields → HGETALL. PresenceApiIT expired-route case.
- M3 Redis down → 500; now 503 ProblemDetail without the cause; doc updated. PresenceControllerTest.
- L5 non-member typing test now also proves a member's typing arrives. L4 (2.2 nodes drop typing payloads mid-rollout, logged) accepted.

### [2026-12-07 17:45] [VERIFY] — Story 2.3 presence, last seen, typing
- Tests: full api verify after the review fixes: 88 unit + 166 IT passed, 0 failed.
- Security: pass — presence and typing members only; non-member/unknown/malformed ids get the same 404 (REST) or silence (typing); typing work bounded per socket (ObjectId-shaped ids only, sync membership read); 503 body names no cause; new logs carry exception class names only.
- Review (cts:quality-reviewer): round 1 FAIL (H1 typing flood) → fixed; round 2 PASS. Accepted low: 2.2 nodes drop typing payloads mid-rollout (logged); throttle entries for valid-shaped unknown ids live ≤ 60 s (rate limits in 4.3).
- Mutations: close no longer stamps lastseen → PresenceApiIT fails; typing membership check removed → CrossNodeDeliveryIT fails.
- Status: pass

### [2026-12-08 16:30] [VERIFY] — Story 2.4 MembershipAuthzIT + MemberJoinRaceIT
- Tests: full `mvnw verify` 88 unit + 174 IT passed / 0 failed; after review fixes MembershipAuthzIT 7/7 + MemberJoinRaceIT 1/1 re-run green.
- Hand mutations: 7/7 membership checks + completeness list killed; two-write join killed; stale-read join equivalent (risks.md).
- Quality review: PASS, no critical/high. Fixed: M1 await fan-out partition assignment before first push (support/FanoutReady), M2 race add-spin exits when all sends are done (no hang), L3 docs say "controller route", L4 non-blank body + Content-Type in the sameness check. Not fixed: L5 collection count (no upsert in src/main).
- Security: test-only change, no new dependency; gate 6 now enforced.
- Status: pass

### [2026-12-08 16:45] [VERIFY] — Story 3.1 POST /sync + OfflineSyncIT (release gate 4)
- Tests: 99 unit + 182 IT passed / 0 failed (full `./mvnw -B verify`); SyncServiceTest 11, OfflineSyncIT 7, MembershipAuthzIT 8
- Mutants: join clamp ignoring cursor, no clamp, no hasMore look-ahead, any-member — all killed; quiet-conversation skip killed by SyncServiceTest
- Review: PASS; fixed cursor-rule/limit/N+1/request-size docs, sync helper asserts 200 with a non-trivial stranger, exactly-200 boundary test; M1 response size → read-state-only conversations capped at 100 (user choice); M2 N+1 accepted and documented
- Security: membership from the caller's own conversation list only; foreign/malformed/unknown cursors ignored (MembershipAuthzIT); body validated (≥0, ≤1000 keys, key ≤64)
- Incident: Docker Desktop engine returned Internal Server Error twice (two runs lost, no tests executed); fixed by killing all Docker processes incl. stale com.docker.backend and restarting
- Status: pass

### [2026-12-08 22:30] [VERIFY] — Story 3.2 React client core (auth, ChatSocket, OutboxQueue, MessageStore, gap repair)
- Tests: 85 Vitest passed / 0 failed (11 files); GapRepairTest 9 cases (release gate 5); tsc, oxlint, vite build clean. API unchanged (no Java diff)
- Mutants: 17/17 killed (single-flight sync, cursor jump, legal-gap grace, join floor, read-state max merge, dead gaps, follow-up, paging, 4409, connect-error backoff, ping before auth, clientMsgId reuse, renewal and init single-flight, READ raises DELIVERED)
- Review: PASS, 4 medium + 5 low. Fixed: M1 fresh hole skipped for good → 30 s grace on device clock; M2 sync read state overwrote live receipts → max merge; M3 StrictMode double init exchanged the code twice → single-flight init; M4 connect errors hung in connecting → backoff; L5 silence check from open; L7 dead gaps dropped; L9 ended session → sign-in screen. Accepted (risks.md): L6 >1000 cursors by key order, L8 retry can reorder concurrent sends
- Self-found: refresh-token rotation vs automatic renew → on-demand single-flight renewal
- Smoke (compose + API + Vite, Chrome): PKCE S256 redirect, seed user sign-in, code stripped from URL, one token exchange under StrictMode, socket Online through the proxy, POST /api/v1/sync 200; no Hdra tokens in localStorage
- Security: tokens in memory only, never in URLs; access token in auth frame / Authorization header; public client + PKCE
- Status: pass

### [2026-12-09 14:30] [VERIFY] — Story 3.0 user directory
- Tests: 109 unit + 197 integration passed / 0 failed (full `./mvnw verify`); ConversationsApiIT re-run after review test added: 20/20; spotless check pass
- Mutation: 9/9 killed (peer/group/add checks, add-check-after-authz, caller exclusion, quoted regex, min query, refresh, failed-write-not-cached)
- Security: independent review PASS (no critical/high); regex text-only + index-bounded (explain test), email never returned, ids validated before echo
- Status: pass

### [2026-12-09 15:45] [VERIFY] — Story 3.0 CI fix: SonarCloud S8745 (two @BeforeEach per class)
- Tests: GatewayRedisDownIT, ConversationsApiIT, HistoryApiIT, MessagePublishIT 47 passed / 0 failed; test-only change, main code unchanged since the full verify (109 + 197 pass)
- Security: pass (no production code changed)
- Status: pass

### [2026-12-10] [REVIEW] — Story 3.3 independent review: FAIL (1 high, 6 medium, 4 low)
- High: a held READ (offline) was valued at flush time, so it could cover messages synced after the user looked. Fixing all 11 findings before the browser smoke test.
- Fixed (2026-12-10): 1 READ pinned at markRead time; 2 READ re-marked when the store cursor moves; 3 session receipts resent after every reconnect ($max-idempotent); 4 tick others = table members ∪ read-state members; 5 refresh deletes only rows present before its GET; 6 unread counted via cursor filter().count(); 7 Promise.allSettled before the receipt flush; 8 10 s backoff after a failed refresh; 9 focus trap in the dialog, chat heading takes focus after start; 10 useLiveQuery reports failures, keys include the db name; 11 auto-scroll only at the bottom or for my own message. Accepted: a removed member's ticks stay ✓ until the table refreshes on the next connect (≤ 5 min with token reconnects).
- Web tests 139/139 (stable ×4), coverage 99.38% lines; mutation 24/24 killed after dropping a redundant focus guard the 25th mutant exposed.

### [2026-12-10 09:58] [SMOKE] — story 3.3 on the compose stack
- amina in Chrome (seed user), youssef as a WebSocket script through Keycloak's own login form.
- Pass: directory search finds "Youssef Test"; DM started; send → ✓ → ✓✓ → read in about 4 s; reply arrives live with name and preview; API stopped → "Offline" banner, 🕓 pending; API back → queued message flushed, then READ up to a later seq turned it read ($max cumulative); reload restores the list from Dexie, no unread badge.
- Found and fixed: read tick #2F80ED on saffron 2.18:1 (below 3:1); dark-mode text on own bubble 2.37:1; light `--muted` on sand 4.39:1. New `--on-own*` tokens, `--read` retuned, read ticks bold (delivered vs read were indistinguishable once both inks were dark). All 18 token pairs ≥ AA.
- Noted, not fixed: list preview ignores queued (unsent) messages until they are acked; narrow-screen layout not checked live (window maximized), covered by jsdom tests and story 3.4 Playwright.

### [2026-12-11 11:30] [VERIFY] � story 3.4 Playwright E2E + CI job
- Tests: E2E 8/8 passed locally (repeat-each 3: 18/18); web unit 139/139 passed; build ok; oxlint + prettier clean (EOL-insensitive; CRLF-only warnings are the known local issue).
- Security: pass. Only new credential is the local seed user karim (same pattern as amina/youssef); CI master key generated per run, never printed; no event data interpolated into scripts; job inherits contents: read. Trivy runs in CI (not installed locally).
- Status: pass


### [2026-12-11 20:40] [VERIFY] - story 4.1 API (presign, IMAGE messages, signed view URL, thumbnails)
- Tests: ./mvnw verify BUILD SUCCESS - 221 unit + 234 IT passed, 0 failed; Spotless + ModularityTest green; JaCoCo gate met.
- Security: pass. Membership checked before any store HEAD (identical NOT_MEMBER/404 for non-member/unknown/malformed); type+size signed into presigned PUT and re-checked by HEAD; key prefix bound to conversation; URLs never logged; per-format decode caps (PNG 40/JPEG 24/WebP 16 MP) + Errors mapped to FAILED; bounded S3 reads. Two-stage reviews PASS for all three batches (B3 after one FAIL round). Trivy runs in CI on the new deps (thumbnailator 0.4.21, imageio-webp 3.15.3, AWS SDK 2.60.3).
- Status: pass

### [2026-12-12 12:00] [BLOCKER] — 4.1 web e2e: Nuzul stack holds 9092/6379
- Nuzul compose (kafka, redis, keycloak, ES, postgres + e2e proxy, ~2.4 GB, not started by this session) is up; Hdra compose needs the same Kafka/Redis host ports; Docker VM 8 GB.
- Asked owner: stop Nuzul / wait / rely on CI e2e job. Quality review running meanwhile.
- Resolved: owner chose "Let CI run it" (2026-12-12).

### [2026-12-12 12:40] [VERIFY] — 4.1 web: photos (attach/paste, upload, bubble, viewer)
- Tests: 179 passed / 0 failed (vitest, 23 files); tsc -b (app + e2e) clean; oxlint --deny-warnings clean; vite build ok.
- Quality review (cts:quality-reviewer): PASS, no critical/high. Fixed 6 of 7 medium/low: XHR timeout (180 s) + abort on stop; previews capped at 20 (oldest revoked) and dropped on failed enqueue; sequential encode in pick order; MediaUrls.clear drops in-flight answers; thumb URL rejection falls back to full; viewer in a portal (out of the aria-live log), document-level Escape/Tab, same list key across ack.
- Not fixed (by design): a text sent while a photo uploads goes first — server order is send order, as in WhatsApp; documented in the PR.
- Security: pass — npm audit (prod) 0 vulnerabilities; no presigned URL persisted (Dexie holds id/mime/size/w/h only) or logged; UploadError never includes the URL; img src only server URLs or blob:; non-images refused, output always JPEG.
- E2E: web/e2e/media.e2e.ts written; local run skipped (Nuzul stack holds 9092/6379; owner chose CI e2e). Result to be read from CI.
- Status: pass

### [2026-12-12 13:00] [VERIFY] — 4.1 web: CI lint fix (prettier on e2e/media.e2e.ts)
- Cause: CI web job red — prettier --check flagged e2e/media.e2e.ts (local formatting pass covered src/ only).
- Fix: formatting only (4+/1-), no logic change. Tests: unchanged since the 12:40 run (179 passed); oxlint clean; tsc -b (app + e2e) clean; prettier clean on every changed file (4 untouched e2e files flagged locally for CRLF only).
- Security: no code change.
- Status: pass

### [2026-12-13 16:00] [VERIFY] — Story 4.2 envelope encryption + key versioning
- Tests: full api verify (-Xmx1g) exit 0: 279 unit + 252 IT passed / 0 failed / 0 skipped (incl. CrossNodeDelivery, LiveDelivery, MessagePublish, OfflineSync, EnvelopeEncryptionIT, SchemaIntegrityIT, ModularityTest); spotless clean
- Security: pass — spec + quality reviews per batch (0 critical/high; all medium/low fixed); logs/exceptions carry ids, versions, kekIds, counts only; AAD binds conversation (+version for wrapped keys); known limit (v1 bodies after old master key removal) documented in security §5 runbook
- Status: pass

### [2026-12-14 14:20] [VERIFY] — Story 4.3 rate limits + socket cap (Batches 1-3 + docs)
- Tests: api 317 unit + 270 IT passed, 0 failed (full verify, -Xmx1g); web 183 passed, tsc/oxlint/prettier clean
- Security: pass — spec + quality reviews PASS on all three batches (0 critical/high); no user id in logs/429 bodies/close reasons (tested); fail-open documented (security §7); known gaps listed there
- Status: pass

### [2026-12-16 10:40] [VERIFY] — story 4.4 delete for everyone (batches 1-4)
- Tests: api 367 unit + 297 IT passed, 0 failed (mvnw verify, -Xmx1g); web 227/227 (vitest --maxWorkers=2); tsc, oxlint, prettier (repo-wide) clean
- Security: pass — new logs carry ids and exception class names only; no dependency changes; npm audit 0; MembershipAuthzIT covers the new route; accepted gaps documented in security §8
- Status: pass

### [2026-12-16 11:20] [VERIFY] — flaky MongoConversationKeyStoreIT.neverPrintsTheWrappedBytes (CI red on PR #22)
- Cause: test used a random ObjectId whose hex can contain "42", the byte it asserts is absent from toString(); redaction itself correct. Pre-existing (4.2), not 4.4.
- Fix: fixed id "aaaa…" in that test only. Tests: MongoConversationKeyStoreIT 8/8; spotless clean
- Security: pass — test-only change
- Status: pass

### [2026-12-16 13:05] [VERIFY] — S4 delete e2e scenario + CI video upload (pre-push)
- Tests: e2e tsc (tsconfig.e2e) clean, oxlint + prettier clean, Playwright lists the new test; scenario itself runs only in CI (Nuzul stack holds local ports, owner decision 2026-12-12) — CI result logged after push
- Security: pass — test + workflow only; upload-artifact pinned to the same SHA already used
- Status: pass

### [2026-12-17 15:55] [VERIFY] — story 5.1 feature flags (full api verify)
- Tests: 410 unit + 319 IT passed / 0 failed (MAVEN_OPTS=-Xmx1g ./mvnw -o verify, BUILD SUCCESS)
- Security: pass — authz review of /api/v1/admin/** (matcher order, path tricks, realm_access only), input validation, no Mongo injection, no secrets in diff (dev realm seed password only); Redis ACL note added to security doc
- Status: pass

### [2026-12-18 17:40] [VERIFY] — story 5.2 AI catch-up summary
- Tests: api 466 unit + 348 IT passed / 0 failed (full verify, -Xmx1g); web 262 passed / 0 failed; lint + tsc (app + e2e) green. E2E summary spec typechecked; first run in CI (local stack blocked by Nuzul ports).
- Security: pass — two-stage reviews per batch (authz uniform 404 + MembershipAuthzIT case, admin-only opt-in with disclosure, prompt-injection sanitising, plain-text rendering, no content in logs, fail-closed quota, fail-fast on blank key); npm audit (prod) 0 vulnerabilities; Trivy runs in CI on the new Spring AI deps.
- Status: pass

### [2026-12-18 18:05] [VERIFY] — story 5.2 CI fix (Sonar S5145, e2e text prefix)
- Tests: SummaryServiceTest/CatchUpServiceTest/ConversationServiceTest/ModularityTest 37 + SummaryApiIT/ConversationSettingsIT 23 passed / 0 failed; e2e typecheck + prettier green.
- Security: pass — log lines now use the stored id only.
- Status: pass

### [2026-12-20 17:20] [ISSUE] — RateLimiterRedisIT flakes under memory pressure
- Seen: full verify 2 failures (twoNodesShareOneAllowance, usersAndScopesAreIndependent: 21st token allowed), then isolated run 1 failure (Redis not connected within 10 s). ~3.6 GB free RAM.
- Cause: timing. Burst 20 refills 2/s, so 20 acquires slower than ~0.5 s let one more through; connection waits are bounded at 10 s. Untouched by story 5.3.
- Evidence: two isolated reruns 7/7 green. Option later: freeze refill (tiny per-minute) in this IT.
- Status: open (pre-existing, not blocking)

### [2026-12-20 17:22] [VERIFY] — story 5.3 cleanup jobs
- Tests: api unit 482 passed / 0 failed; api IT 356 run, 354 passed, 2 failed in RateLimiterRedisIT (timing flake above, rerun 7/7 green twice); CleanupJobsIT 8/8. Web untouched.
- Coverage: 96.34% lines (JaCoCo, unit + IT, from the full run); new jobs classes 100% except SchedulingConfig.Nightly (cron wrapper, off in tests) and M013's duplicate-sequence branch.
- Security: no new endpoint; deletes double-guarded (tombstone + cutoff in the Mongo filter, media layout regex in MediaInventory); listing confined to media/; logs carry job names, dates, counts, execution ids only; S3 errors logged by code. New dep spring-boot-starter-batch 4.1.2 / Batch 6.0.6 (Trivy runs in CI).
- Status: pass

### [2026-12-20 17:15] [ISSUE] — CI red on PR #26: zone test depended on Morocco's tz rules
- CleanupStepsTest expected Africa/Casablanca = UTC+1 on 2026-12-20; CI's JDK 21 tzdata gives UTC+0 (local JDK 25 gives +1). Morocco's offset is a projected rule, so the test was wrong, not the code.
- Fix: zone tests use Asia/Tokyo (fixed +9). Note: local JDK is 25, CI is 21.
- Status: fixed

### [2026-12-20 17:16] [VERIFY] — CI fix for story 5.3 zone tests
- Tests: CleanupStepsTest 9/9, CleanupSchedulerTest 4/4 (only test files changed; main code identical to the full verify of 17:22).
- Security: no production change.
- Status: pass

### [2026-12-20 17:35] [ISSUE] — CI red on PR #26: SonarCloud gate, new reliability C
- java:S8700 (BUG, major) CleanupScheduler: Duration.between on LocalDateTime start/end, wrong by an hour across a DST change. Tests themselves were green on CI (run 50655324126).
- Fix: place both in ZoneId.systemDefault() (Batch stamps JVM-local times) before measuring. Log line only.
- Status: fixed

### [2026-12-20 17:37] [VERIFY] — Sonar fix for story 5.3
- Tests: CleanupSchedulerTest 4/4, CleanupJobsIT 8/8.
- Security: no change in behaviour; duration in a log line only.
- Status: pass

### [2026-12-20 19:42] [VERIFY] — sprint 5 recording log
- Tests: main CI run 50668690877 all 5 jobs green (e2e 23 recorded flows passed).
- Security: logs only; recordings stay gitignored (test users, no real data).
- Status: pass

### [2026-12-20 21:50] [ISSUE] — 6.1 drain never lifted after a context restart
- Full verify: 22 ITs (ThumbnailIT, MembershipAuthzIT, DeleteFanoutIT, PresenceApiIT, UsersApiIT) got no frame within 5 s; ThumbnailIT passed alone. Cause: Spring Framework 7's test context cache pauses idle contexts (SmartLifecycle.stop) and restarts them; GatewayDrain.stop set draining and start never cleared it, so every new socket got 4503. Also a real bug for any stop/start.
- Fix: GatewayHandler.resume(), called by GatewayDrain.start(); test aRestartedLifecycleAcceptsSocketsAgain (red, then green). Status: fixed, full verify rerun.

### [2026-12-20 22:10] [VERIFY] — Story 6.1 Helm chart, drain, web image, Argo CD
- Tests: api unit 488/488, IT 356/356 (full verify, BUILD SUCCESS); web 264/264, lint clean; deploy/validate.sh: chart 13+13 valid, platform/argocd 8 valid, unpinned-tag refusal; web/docker/test-config.sh all pass; web image smoke (headers, CSP, SPA fallback, refuses start without authority); Mongo manifest behaviour in Docker (read-only root uid 999, rs-init idempotent, app user scoped).
- Security: pass — no secrets in diff; Trivy config 0 HIGH+ (KSV-0109 false positive scoped-ignored; LOW/MEDIUM accepted in deploy/README); non-root, read-only, caps dropped, no SA token everywhere; Mongo auth + keyfile, app user readWrite+dbAdmin on hdra only; ingress NetworkPolicies; CSP without unsafe-*; access log without query strings. Accepted gap: passwordless shared Redis (security doc §9), Nuzul PR #38 green.
- Status: pass

### [2026-12-21 10:55] [VERIFY] — pin production image tags (chore/pin-prod-tags)
- Tests: helm lint --strict prod values pass; render shows both images at fe69d84…; emptying api or web tag is refused ("pin image.tag"). kubeconform not installed locally → covered by CI job deploy.
- Security: diff is two tags, a comment and validate.sh; no secrets. Both GHCR images pull anonymously (HTTP 200), so no pull secret is needed.
- Status: pass

### [2026-12-21 11:25] BLOCKER — no SSH to the k3s node for 6.1 Batch 2
- Node mizan-node 144.24.200.83 (user ubuntu, from OCI console). Ports 80/443 open, 22 and 6443 filtered from this machine.
- Host key already in known_hosts, so SSH worked before: likely the VCN security list allows 22 only from an old public IP.
- Status: open, owner decides how to restore access.
- [2026-12-21 11:40] RESOLVED (owner approved option A): OCI security list mizan-node, port 22 rule source 196.75.112.116/32 → 196.64.121.105/32 (port unchanged, 4 ingress rules: 22, 443, 80, ICMP). SSH ubuntu@144.24.200.83 works; k3s node Ready v1.37.1.

### [2026-12-21 11:50] BLOCKER — shared node has no Nuzul platform (6.1 Batch 2)
- Node mizan-node runs Mizan (Argo app mizan-preprod, ns mizan + platform: kafka, keycloak, postgres, clamav). No nuzul namespace, no Nuzul Argo root, no Redis.
- Hdra expects nuzul-redis.nuzul.svc, Nuzul's Kafka and Keycloak (auth.nuzul.example). First-deploy step 1 ("Nuzul's root synced and healthy") is not met.
- Headroom fine: 17 GiB available of 23. Hosts still placeholders (hdra.example).
- Nothing created on the cluster. Status: open, owner decides.

### [2026-12-21 14:21] [VERIFY] — story 6.2: Terraform media/CDN/backups, CloudFront signer, backup CronJob, docs
- Tests: 859 passed / 0 failed (api verify -Xmx1g: 10 failed in shared Redis/migration-lock ITs under load from another session's ~33 Testcontainers; the 4 classes re-run alone: 22/22 pass). terraform test aws 10/10, bootstrap 2/2; fmt clean; web/docker/test-config.sh pass; helm lint + render with prod values pass. Local backup/restore drill (Batch 3) pass.
- Security: pass — least-privilege IAM (backup write-only), private bucket via OAC, key never in state/logs, no secrets in tree (only PEM header constants and a negative fixture). tflint/Checkov/kubeconform/Trivy run in CI only.
- Coverage: line 96.3%, branch 87.8% (JaCoCo from this run's exec)
- Status: pass

### [2026-12-21 14:40] CI red on PR #29 — Checkov CKV_AWS_259
- terraform job: HSTS response header policy lacked `preload`. Fix: `preload = true` (harmless on *.cloudfront.net; only matters if a domain is submitted to the preload list). terraform test 10/10 still pass. Other jobs at the time: deploy, web, security pass.

### [2026-12-22 15:03] [VERIFY] — story 6.3 OTel tracing, six design metrics, dashboard, chart wiring
- Tests: API 904 passed / 0 failed (543 unit, 361 IT) on Tomcat 11.0.29; web 264/264, lint clean; validate.sh green; 22 dashboard queries parse (dashboard not yet seen with live data)
- Security: pass. Trivy fs found CVE-2026-118028 (critical, tomcat-embed-core 11.0.27 from Boot 4.1.2, RewriteValve, unused here): fixed with tomcat.version 11.0.29, rescan clean. No secrets. Trivy config 0 HIGH+. /actuator/prometheus is anonymous GET, in-cluster only (security doc §9); no ids or content in tags or spans
- Status: pass
- Note: Surefire logged once "kill self fork JVM, 30 s after System.exit(0)" after the IT run (all results already in, build green): a slow JVM shutdown to watch, not investigated.

### [2026-12-23] [ISSUE] — Local verify stopped by low memory
- Cause: each Spring test context starts its own Mongo/Kafka/Redis/SeaweedFS and the cache keeps them all (9 sets, about 36 containers), with an image build and Trivy beside it. Unit tests had passed (543); ITs gave no result.
- Fix: run verify alone with JAVA_TOOL_OPTIONS="-Xmx1g -Dspring.test.context.cache.maxSize=3". No test skipped.
- API image on Boot 4.1.3 / Tomcat 11.0.29: Trivy CRITICAL (fixable) clean, exit 0. Use the trivy-cache volume; without it the DB downloads run into the 5 min timeout.

### [2026-12-23 10:06] [VERIFY] — Spring Boot 4.1.3 for CVE-2026-59414
- Cause: Trivy CRITICAL in spring-boot-security 4.1.2 (EndpointRequest/PathRequest and trailing slashes). Neither matcher is used in api/src/main. PR #30 was merged (09:01 UTC) before the bump, so main is red on its security and images jobs.
- Fix: spring-boot-starter-parent 4.1.3; tomcat.version=11.0.29 stays, because Boot 4.1.3 brings 11.0.27.
- Tests: api verify 543 unit + 361 IT, 0 failures / 0 errors. Web unchanged. e2e runs in CI.
- Security: pass — local Trivy scan of the amd64 Jib image, CRITICAL + ignore-unfixed, vulnerabilities only: 0 findings
- Status: pass

### [2026-12-23 10:28] [ISSUE] — 6.4: one API replica misses the load target; fan-out is the first bottleneck
- 2 000 sockets / 1 000 msg/s offered (768 Mi, laptop): missed. Server metrics: 243 917 acks, 12.8% within 200 ms; 4 236 messages fanned out. 686 sockets closed as idle. GC overhead 41-46%, old gen full, Mongo pool 100/100 with about 1 200 waiting. k6 summary lost (hung on close, then hard-stopped).
- 200 sockets / 100 msg/s: 5 998 sent, all acked and delivered, in order. Ack p99 363 ms (median 41), delivery p99 7.31 s (median 2.8 s). GC 1.3%, no pool wait: the fan-out lags on its own.
- Cause (code): FanoutListener has no concurrency set, so one thread serves all 6 partitions, one message at a time, with a Mongo read each. Full heap cause not proven: queued sends are the likely source.
- Harness fix: load/run.sh ends a hung k6 by stopping the API after scraping it.
- Status: open, owner decides on tuning

### [2026-12-23 13:20] [ISSUE] — 6.4: correction of the fan-out diagnosis, and lost live pushes
- The 100 msg/s runs were taken on a cold JVM (JIT about 170 s of CPU in 2 min, API near 3-4 cores). Same new build: delivery p99 24.06 s, then 3.98 s. They do not prove the single thread is the bottleneck.
- Old build, warmed up 180 s: ack p99 232 ms (median 32), delivery p99 1.98 s (median 54 ms). New build not measured warm yet.
- That run lost 400 live pushes: 14 939 fanned out, 14 539 handed to sockets, no listener retries. So lost after Kafka (route lookup, Redis pub/sub or node channel). Cause not proven, app.log of the run not kept. Messages are stored; client sync repairs the gap.
- Status: open

### [2026-12-23 14:10] [ISSUE] — 6.4: warmed-up A/B of fan-out concurrency, and the full load again
- "Lost" 400 was the script: a pair's sockets opened 9 s apart, so early messages went to an absent peer. load/chat.js now starts a pair once both are online: 0 lost in both later runs, fanned out = delivered (14 930).
- 100 msg/s, 180 s warm-up. Old (1 consumer): ack p99 232 / 338 ms, delivery p99 1.98 s / 469 ms. New (6 consumers): ack p99 167 / 412 ms, delivery p99 252 ms / 1.85 s. No difference can be claimed: spread within a build is larger than between builds.
- 2 000 sockets / 1 000 msg/s, new build, 120 s ramp: collapsed during the ramp. App at 768/768 Mi, CPU stuck near one core, 0 acks for messages sent in the hold, all 2 000 sockets dropped; metrics endpoint did not answer.
- Memory limit is the likely first wall at full load (old run: old gen full, GC 41-46%); what fills the heap still not proven.
- Status: open, owner decides on memory

### [2026-12-23 21:40] [ISSUE] — 6.4: heap cause proven (Batch 1)
- Two runs at 768 Mi, 2 000 sockets, 30 s hold: collapsed again, 0 acks for messages sent in the hold. JVM picks SerialGC (container under 1 792 MB; 1.5 GiB would still get Serial). 72 full GCs in the first run.
- Live heap (jcmd histograms) 150 MB before the ramp → 376 MB of 384 near its end: byte[] +107 MB, char[] +56 MB (32 KB text buffer per socket), virtual thread stacks +38 MB. Per-socket Tomcat buffers are the main growth, so B2 goes ahead as planned.
- Also seen, not changed: spring-modulith-actuator/-runtime keep ArchUnit's model in the production heap (24 MB in its own classes, plus strings); /actuator/modulith has no user in the repo. Owner to decide.
- Status: fix in progress

### [2026-12-23 21:56] [ISSUE] — 6.4 full load after the memory fix: sockets hold, target still missed
- 1.5 GiB, G1, 1 KB binary buffer; 2 000 sockets / 1 000 msg/s, 120 s ramp, 300 s hold: 0 dropped sockets, 0 refused, 0 misordered, GC overhead 1.8%, 1.31 GiB peak. Ack p99 139 s (median 79 s), 190 185 of 299 621 acked during the test, 0 live deliveries of messages sent in the hold.
- Next bottleneck: Mongo pool 100 in use, 1 897 waiting. The fan-out shares that pool with sends; 5 "consumer poll timeout" warnings, only 4 507 messages fanned out. Laptop also busy (app 2-2.5 cores, Mongo 2.5-3 of 8), so the cluster's own limit is unknown.
- Per the plan: no more tuning in 6.4; highest passing load is measured next.
- Status: memory fixed; throughput open

### [2026-12-23 22:01] [ISSUE] — 6.4: 2 000 sockets at 200 msg/s
- 180 s ramp, 60 s hold: 11 974 sent, all acked and delivered, 0 lost, 0 dropped, in order. Ack p99 336 ms (median 55), delivery p99 5.88 s (median 1.19 s): both latency targets missed. No Mongo pool wait, GC 0.6%, so the fan-out lags on its own here.
- 100 msg/s at 2 000 sockets not measured: run stopped, owner ended the session.
- Status: open

### [2026-12-24 20:24] [ISSUE] — 6.4: 2 000 sockets at 100 msg/s, both latency targets missed
- 180 s ramp, 60 s hold: 5 946 sent, all acked and delivered, 0 lost, 0 dropped, in order. Ack p99 291 ms (median 27), delivery p99 608 ms (median 40); memory 1.15 GiB, GC 0.3%. Server-side, ramp included: 99.4% delivered within 500 ms, 97.8% acked within 200 ms.
- So no rate measured at 2 000 sockets passes. Report: docs/load-test-hdra.md.
- Status: open, tuning is the owner's call (follow-up story)

### [2026-12-24 20:24] [VERIFY] — story 6.4 load test, fan-out concurrency, gateway memory
- Tests: API 907 passed / 0 failed (543 unit, 364 IT, all 38 IT classes, in 4 parts one after the other); spotless clean; validate.sh green. Web unchanged, not run locally; e2e runs in CI.
- Security: pass. Trivy fs (repo files, HIGH+, secrets), config (HIGH+) and API image (CRITICAL) clean. Binary WebSocket frames now limited to 1 KB, text stays 16 KB (GatewayIT).
- Load target: NOT met, reported as such. The story delivers the test and report, not the target.
- Status: pass

### [2026-12-24 21:09] [ISSUE] — Test run for chore/drop-modulith-runtime stopped, low memory
- Stopped by the harness, not a test failure. No full result for this branch yet: not verified, not pushed.
- Status: open

### [2026-12-24 21:17] [VERIFY] — Spring Modulith runtime out of production
- Tests: API 907 passed / 0 failed (543 unit, 364 IT, all 38 IT classes). The first run was stopped for low memory after 846 tests; its last part (61 IT) was run afterwards on the same code. Spotless clean.
- Security: pass. Trivy fs on the commit (HIGH+, secrets) clean; dependencies only removed, one actuator endpoint less.
- Status: pass

### [2026-12-24 21:48] [ISSUE] — 6.6: first load runs worse than 6.4, but the laptop was slower
- 100 msg/s: ack p99 1.53 s, delivery p99 1.66 s. 200: ack p99 3.91 s, 11 349 lost live pushes. 1 000: ack p99 3 min, 153 866 lost.
- Setup requests, before any load, had a median of 53-62 ms against 32-33 ms in the 6.4 runs, so the machine itself was slower: no conclusion about the change. A/B with both images, alternating, is next.
- Status: open

### [2026-12-24 21:58] [ISSUE] — 6.6: A/B stopped by low memory after 1 of 4 runs
- Old build, 200 msg/s: ack p99 167 ms, delivery p99 2.82 s, 0 lost; setup median 32 ms, so the laptop was at normal speed again. New build: no result (stopped mid-run, not a test failure). Stack removed.
- Whether 6.6 helps is unknown. perf/fanout-recipients stays local: no full suite, not verified, no PR.
- Images hdra-api:ab-old / ab-new are kept for the remaining runs (new, new, old).
- Status: open

### [2026-12-25 09:30] [ISSUE] — 6.6: A/B at 200 msg/s inconclusive, new build unstable
- Delivery p99 old / new / new / old: 2.82 s / 1.44 s / 31.08 s (3 261 lost pushes) / 8.48 s. Ack p99: 167 / 112 / 1 430 / 333 ms. Every message acked.
- The change does what it says: seq $inc 23-28 → 5 ms, receipts 22-25 → 4.5 ms, conversations reads halved (ab2-new).
- But messages.insert, same code in both, was slow in 3 of 4 new-build runs (53-150 ms, against 15-31 in all old ones). Laptop throttling or the change: not known. Rebalances ruled out (startup only).
- Next: 100 msg/s, new/old/old/new, with host CPU speed sampled. No push until this is settled.
- Status: open

### [2026-12-25 09:46] [ISSUE] — 6.6: no net gain shown, slow tail in the new build
- 100 msg/s, new/old/old/new: ack p99 126 / 64 / 122 / 958 ms; delivery p99 180 / 93 / 174 / 1 070 ms; 0 lost in all. c4-new misses both targets, the other three meet them.
- Medians are slightly better on the new build (ack 16-17 against 21-22 ms); seq $inc 10 → 2 ms, receipts 10 → 2 ms. messages.insert: old 9.5 / 10.6 ms, new 11.6 / 24.8 ms.
- Host CPU speed and load in c4-new look like c3-old's (load/.out/c-host.txt), so throttling does not explain it. The change is the main suspect; cause not found. Untested idea: with the seq and receipts no longer waiting, the insert alone meets the journal flush.
- The old build now meets both targets at 100 msg/s in 2 of 2 runs; the 6.4 report says missed (291 / 608 ms). The laptop's run-to-run spread is that large.
- Status: open

### [2026-12-25 20:15] [VERIFY] — story 6.5: cross-node e2e, versions 1.0.0, release docs
- Tests: API 907 passed / 0 failed (543 unit, 364 IT, 38 IT classes); web 264/264, lint and build clean; Playwright 13/13 on two replicas (9 scenarios + 4 setup). The six release-gate tests are among them. After the Playwright run only the recording size changed (lint and tsc clean).
- Security: pass. Trivy fs (HIGH+ with a fix, secrets) clean on tracked files plus the new ones. No application code changed.
- Not run locally: kubeconform (not installed) and Trivy config; helm lint passed. The CI job deploy covers them.
- Status: pass

### [2026-12-25 20:26] [ISSUE] — main CI hung after PR #34: JVM deadlock with Kafka consumers on virtual threads
- Run 51841254518, attempt 1: api job silent for 15 min while GatewayIT created its Kafka admin client; cancelled to get the log. Attempt 2 green (7/7).
- Cause: Boot runs Kafka listeners on virtual threads (spring.threads.virtual.enabled). On Java 21, closing consumers pin their carriers in AppInfoParser (static synchronized, logs inside). In the log exactly 4 of 7 consumers entered it and never left (4-CPU runner), the other 2 fan-out consumers never got a carrier, and the next Kafka client waited for the monitor.
- Reproduced outside the app with Kafka's own class: virtual/Java 21 hung in round 2; platform/Java 21 and virtual/Java 25 fine for 1 500 rounds. Local suites ran on Java 25, so they could not show it.
- In production (Java 21 image) it can hit a replica while its consumers close (shutdown, rollout) and stop every virtual thread.
- Fix: listeners on platform threads (KafkaListenerThreadsConfig, both container factories); HdraApiApplicationIT test, red before the fix; 20 min timeout on the api CI job. v1.0.0 waits for it.
- Status: fixed on fix/kafka-listener-threads, awaiting the owner's merge

### [2026-12-25 22:00] [VERIFY] — Kafka listeners on platform threads (Java 21 deadlock)
- Tests: API 908 passed / 0 failed (543 unit, 365 IT) on Java 21, as in CI and the image; no listener shutdown timeout. The new test failed without the fix for both listeners, one after the other. ModularityTest passes. Web unchanged.
- Note: Surefire ended the IT JVM 30 s after exit, while it was still closing contexts one by one (laptop only, no CI run shows it).
- Security: pass. Trivy fs (HIGH+ with a fix, secrets) clean; no new dependency, endpoint or setting.
- Status: pass

### [2026-12-26 08:45] [VERIFY] — story 7.1: groups in the web app
- Tests: API 927 passed (554 unit, 373 IT, all 38 IT classes) on Java 21; web 287/287, lint and build clean; Playwright 16/16 on two replicas (12 scenarios, 4 setup; in two runs), incl. groups live across replicas.
- One IT failed in the full run: RestRateLimitIT lists every route on purpose and lacked the new one. Added (write class), class re-run 5/5.
- After the last Playwright run only the group title's focus ring style changed (screen tests, tsc and lint re-run).
- Spec check: 14 scenarios checked / 0 failing — add-groups-web, merged into docs/specs/groups.md.
- Browser check: keyboard only, 1280 px, 900 px dark, Pixel 7 dark.
- Security: pass. Trivy fs (HIGH+ with a fix, secrets) clean on the files committed; the new route is in the membership gate and rate limited; the frame carries an id only.
- Not run locally: kubeconform (not installed); no deploy file changed.
- Status: pass
