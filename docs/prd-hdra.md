# PRD: Hdra — real-time chat

Owner: PM · Status: DRAFT

## 1. Problem statement
This is the second portfolio product (after Nuzul) and it closes the CV gaps Nuzul does not:
**MongoDB** (13 of 53 Java offers), **WebSocket / real-time** (6), **GenAI** (6 of 53, 10 of 92), Redis used for real work, and
**OpenTelemetry**. A WhatsApp-style chat is the classic second system-design interview question, so the project doubles as rehearsal.
Source: `../find a remote freelance job/market-gap-2026-11-16.md`.

## 2. Goals and success metrics
| Goal | Metric | At v1.0.0 (2026-12-25) |
|---|---|---|
| Correct messaging under failure | The six release-gate tests (test strategy) are green in CI | Met |
| Cross-node delivery proven | Two app replicas on k3s; a message sent through pod A arrives through pod B, shown in a demo video | Partly: shown in a recorded browser test with two replicas on Docker Compose, not on k3s |
| Latency | Server-side delivery latency p99 < 500 ms at 1 k msg/s in a k6 WebSocket test | Not met: 1 k msg/s overloads one replica on a laptop (`load-test-hdra.md`) |
| Quality | ≥ 80 % coverage, Sonar gate green, 0 critical Trivy findings | Met |
| Live demo | Public URL with two seeded demo users per visitor session | Open: nothing is deployed; the shared Nuzul platform is not on the cluster |

## 3. Users
Chat users only. A platform admin role exists for flags and moderation (soft delete).

## 4. Scope
**In:** functional items 1–7 of the system design, Step 1. UI in FR/EN (v1.0.0: English only; presence, typing and group management are API only; story 7.1 added group management to the web app).
**Out:** calls, stories, phone sign-up, E2E encryption, native apps, push notifications (port only).

## 5. Requirements
See `system-design-hdra.md`, Step 1. They are binding.

## 6. Constraints
Solo developer + CTS; about 2.5–3 weeks after Nuzul v1.0. Runs on the same k3s cluster: it reuses the shared Redis, Kafka, Keycloak and observability stack
from Nuzul in separate namespaces/realms where that is safe, and adds MongoDB only.

## 7. Risks
| Risk | Mitigation |
|---|---|
| WebSocket behind Traefik + OCI LB idle timeouts | Ping every 25 s; LB idle timeout ≥ 120 s; verified in Sprint 0 — spike 0.4 passed (10 min with pings, 10 min silent; no LB in the path today) |
| LLM cost and data leaving the server | Flag off by default, opt-in per group, 10/day/user cap; the provider is configurable (a local Ollama model works too) |
| Flaky real-time tests | Awaitility with explicit timeouts; no sleeps |

## 8. Timeline
S0 foundation · S1 conversations + send/ack/seq/dedupe · S2 fan-out across nodes + receipts + presence · S3 sync/offline + React app ·
S4 media (S3) + encryption at rest + rate limits · S5 AI summary + flags + cleanup jobs · S6 Helm/k3s + OTel + k6 + v1.0.
