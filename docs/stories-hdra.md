# Stories: Hdra

Owner: Scrum Master · Status: DRAFT · start after Nuzul v1.0 (or interleave once Nuzul Sprint 3 is green)

## Sprint 0 — Foundation
0.1 Monorepo: Spring Boot 4 + Modulith skeleton; React + Vite + TS + Tailwind; lint/format.
0.2 `compose.yaml`: Mongo replica set, Redis, Kafka, Keycloak realm `hdra`, MinIO; `app` service scalable to 2.
0.3 CI as in the devops doc; README with the architecture diagram and the five-step design summary.
0.4 Spike: a WebSocket through Traefik on k3s held open for 10 minutes with a 25 s ping (the risk in the PRD). **Done 2026-12-01: pass** (devops doc).

## Sprint 1 — Conversations and send
1.1 Mongo migrations (own runner, ADR-7): validators + indexes + integrity tests.
1.2 REST: create direct/group conversations, list, members.
1.3 Gateway: `/ws`, auth frame, session registry, ping/pong, frame validation.
1.4 Send: rate limit → `$inc` seq with membership → insert → ack. `SeqOrderingIT`, `DedupeIT`.
1.5 History endpoint (`beforeSeq`).

## Sprint 2 — Fan-out, receipts, presence
2.1 Kafka publish + fan-out consumer + Redis `hdra:node:{id}` channels → `CrossNodeDeliveryIT`.
2.2 Receipts with `$max` + fan-out to sender devices. 2.3 Presence, last seen, typing. 2.4 `MembershipAuthzIT`.

## Sprint 3 — Offline + React app
3.0 User directory: store id/name/email from the token on sign-in, `GET /users?q=` prefix search (id + name only), reject unknown member ids (deferred from 1.2, UX flow 1).
3.1 `POST /sync` + `OfflineSyncIT`. 3.2 React: auth, ChatSocket, MessageStore, OutboxQueue, gap repair + `GapRepairTest`.
3.3 Conversation list, message list, composer, ticks, offline banner. 3.4 Playwright: two users + second device.

## Sprint 4 — Media, encryption, limits
4.1 Presign + upload + thumbnail consumer (SeaweedFS locally, ADR-8). 4.2 Envelope encryption + key versioning.
4.3 Bucket4j limits + socket caps. 4.4 Soft delete for everyone.

## Sprint 5 — AI, flags, jobs
5.1 Feature flags collection + percentage rollout. 5.2 Spring AI summary (Ollama locally, provider by env) + circuit breaker + daily cap.
5.3 Spring Batch cleanup jobs (deleted messages, orphan media).

## Sprint 6 — Production and v1.0
6.1 Helm chart, shared-infra values, Argo CD app. 6.2 Terraform: S3 + CloudFront signed URLs. 6.3 OTel traces through Kafka headers, Grafana dashboard.
6.4 k6 WebSocket test report. 6.5 Playwright video (CTS rule 9), cross-node browser test on two replicas, tag v1.0.0.
6.6 Throughput: one durable write per send, recipients carried in `MessageStored`. **Parked 2026-12-25**: measured on the local
branch `perf/fanout-recipients`, no net gain shown and a slow tail in the new build. Not in v1.0.0.

## After v1.0.0
Deploy to k3s (needs Nuzul's Redis, Kafka and Keycloak on the cluster, real hostnames and secrets), public demo, load test on the node.

## Sprint 7 — Web app catches up with the API
7.1 Groups in the web app: create, info panel, make an admin, live member changes (`docs/specs/groups.md`).
Next: online / last seen, typing indicator, French.
