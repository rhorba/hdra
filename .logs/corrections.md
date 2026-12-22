# Corrections & Plan Changes
<!-- Tracks scope changes, pivots, plan adjustments -->
<!-- Format: ### [YYYY-MM-DD HH:MM] SCOPE_CHANGE/PIVOT/REPLAN — Title -->

### [2026-11-30] [EXECUTE] — Lint: oxlint (Vite template default) instead of ESLint; Prettier added for formatting.
### [2026-11-30] [EXECUTE] — 0.2: MinIO removed from compose (images gone); app host ports dynamic instead of fixed range.

### [2026-11-30] [PLAN] — 1.2 scope switched 🟢 → 🟡 by owner
- Was: three conversation endpoints, user directory deferred to story 3.0.
- Now: + `users` directory (JWT upsert, `GET /users?q=`), members must be known users. No story 3.0 needed.

### [2026-11-30] [PLAN] — 1.2 scope reverted 🟡 → 🟢 by owner
- Final: three conversation endpoints only; user directory deferred to new story 3.0. Plan of 23:30 is back in force.

### [2026-12-06] [CORRECTION] — Story 1.5 B1 deviations from plan
- M006 types joinedSeq but does not require it (plan said required): a node on old code during a rolling deploy (2 replicas from 6.1) would fail every member add. Absent already reads as 0.
- Found + fixed latent bug: Conversation.membersVersion absent (pre-1.2 docs) crashed reads despite "absent = 0" javadoc. Added @PersistenceCreator factory; test aConversationStoredBeforeMembersVersionReadsAsZero.

### [2026-12-06] [CORRECTION] — Story 1.5: M006 back to required
- Quality review M1: the "typed, not required" deviation opened history to members added by old nodes (absent = 0). Owner chose to require joinedSeq (original plan). M006 unpushed, so edited in place; M005 IT writes pre-1.5 shape with bypassDocumentValidation.

### [2026-12-07] [CORRECTION] — Story 2.2: receipts IT lives in CrossNodeDeliveryIT
- Plan said a new ReceiptsIT on two nodes; the two receipt tests went into CrossNodeDeliveryIT instead, reusing its two nodes and containers (saves a third two-node startup, ~1 min of a ~12 min suite). Same coverage.

### [2026-12-08] Story 3.1 — mutation runner launched WSL bash
- Python subprocess `bash` resolved to WSL, so the first mutation run executed nothing ("OTHER FAILURE" ×5). Re-run through Git Bash (`C:\Program Files\Git\usr\bin\bash.exe`): real results. Always check a mutation runner kills one known mutant before trusting a "survived".

### [2026-12-11 10:40] [CORRECTION] � 3.4 plan deltas
- Added users.setup.ts: the directory learns users at first sign-in, so a fresh DB cannot find youssef/karim.
- Added HDRA_MONGO_DB compose override: recreating Keycloak gave the seed users new ids and the dev DB then held duplicate names; dropping the dev DB was refused, a separate E2E DB avoids touching it.
- Offline is simulated by closing the routed socket, not by setOffline alone.


### [2026-12-11 19:00] 4.1 Batch 3 - pixel cap per format
- Plan said one 40 MP cap with subsampled decode. Review showed TwelveMonkeys VP8L ignores subsampling for memory and progressive JPEG buffers coefficients natively. Changed to PNG 40 / JPEG 24 / WebP 16 MP, Errors mapped to FAILED.

### [2026-12-13 14:55] [CORRECTION] — 4.2 plan: Task 3.1 (EnvelopeEncryptionIT) pulled into Batch 2
- Same implementer context, avoids a second cold start. Also added: on ApplicationReadyEvent, rewrapAll runs once when HDRA_MASTER_KEY_PREVIOUS is set (no endpoint needed to rotate the master key).

### [2026-12-18 14:30] [CORRECTION] — 5.2 summary window vs read-on-open
- Found: web marks a conversation read as soon as it opens (ChatView markRead), so a summary requested from inside the chat would always see an empty window.
- Change: POST /summary takes optional afterSeq (the read cursor the client snapshotted at open); window = seq > max(afterSeq ?? lastReadSeq, join boundary) — never earlier than join, so no new data exposure. Added to Batch 3.

### [2026-12-20 11:25] [CORRECTION] — 5.3 plan order
- CleanupJobsIT (task 3.2) written during Batch 2 to prove the Batch wiring against real Mongo/SeaweedFS; it found two config bugs (dotted map keys, missing conversions). Batch 3 keeps unit tests, docs, verify, ship.

### [2026-12-20 20:50] [CORRECTION] — 6.1 task 1.4: no automated tag bump
- Plan said "CD bumps tags in values-prod.yaml like Nuzul"; Nuzul's README describes it but its CI has no such job. A bot commit to main needs contents:write (YAGNI). values-prod.yaml pins a sha, bumped by PR; documented in deploy/README.md.

### [2026-12-20 22:00] [CORRECTION] — 6.1 Batch 3 scope
- No KeycloakRealmImport for hdra: realm-hdra.json is the local realm (demo users, localhost URIs); the prod realm is imported by hand like Nuzul's (deploy/README.md). Kafka and Keycloak need no Nuzul NetworkPolicy change (Strimzi listener open in-cluster; Keycloak via public URL): only Redis changed.
- Prod AI_PROVIDER stays ollama (anthropic without key refuses start). API memory 768 Mi, not the doc's 512 (devops doc updated).

### [2026-12-21 13:30] CORRECTION — 6.2: no orphan/ lifecycle on media
- Devops doc planned "lifecycle deletes orphan/ after 1 day". Story 5.3 sweeps unsent uploads in the app (orphanMediaJob, media/ prefix), so S3 has no orphan/ prefix. Media keeps only abort-multipart. Doc fixed in Batch 4.

### [2026-12-21 15:40] CORRECTION — 6.2 Batch 3 shape
- Planned a chart CronJob (backup.enabled) streaming to S3. Mongo lives in deploy/platform (plain manifests), so the CronJob sits there and ships suspend: true (switched on by PR). Dump goes through a size-limited emptyDir (init container → upload container) rather than a pipe: two images (mongo, aws-cli), no custom image to build.
- Found: mongorestore --oplogReplay refuses --nsExclude; the runbook restores whole archives.

### [2026-12-22 13:52] Repo split and tagged by the OneDrive → local Desktop move
- What: the move left deep files behind and the moved ones carried a OneDrive cloud reparse tag. Node's directory listing reports those as symlinks, so Prettier and tsc found no files ("No supported files", TS18003) while vitest and Maven worked.
- Fix: 297 files restored from git (fed5419); 226 tracked files rewritten as ordinary files, bytes checked, no content diff.
- Baseline after: API unit 526/526, CrossNodeDeliveryIT + TraceContinuityIT 10/10, web 264/264, lint and build green. Full IT suite not rerun yet (6.3 VERIFY).
