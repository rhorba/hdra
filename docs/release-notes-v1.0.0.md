**Hdra — هضرة** is a WhatsApp-style real-time chat platform: 1:1 and group conversations, receipts, several devices per user, offline sync, photos and an AI catch-up summary. v1.0.0 runs on the local stack. **It is not deployed yet**, the load target is not met, and a few features exist only in the API (see *Known limits*).

## What it does
- **No lost or reordered messages after an acknowledgement, by design.** The server gives each message its place in the conversation, stores it, and only then acknowledges it. Resends are deduplicated, and the client repairs gaps by syncing.
- **Works across replicas.** A message sent through one API replica reaches a user connected to another, through Kafka and Redis. No sticky sessions.
- **Receipts**, with several devices per user. In a group, a message turns "read" only once every other member has read it.
- **Offline first.** Messages written offline wait on the device and go out on reconnect.
- **Photos** with thumbnails, uploaded straight to S3-compatible storage. **Delete for everyone** also reaches devices that were offline.
- **AI catch-up summary** for groups that opted in, behind a feature flag, with a daily cap and a circuit breaker (Ollama, Anthropic or OpenAI).
- **Security:** Keycloak sign-in, membership checked on every request and frame, message bodies encrypted at rest with key rotation, rate limits.
- **Operations:** Helm chart and Argo CD apps for k3s, Terraform for S3 and CloudFront, OpenTelemetry traces through Kafka, a Grafana dashboard, nightly cleanup jobs.

## Quality
| Check | Result |
|---|---|
| API tests | 543 unit + 365 integration, all passing |
| Web unit tests | 264, all passing |
| Browser e2e (Playwright, two API replicas) | 9 of 9 scenarios passing |
| Line coverage | API 96.5 %, web 98.9 % |
| Release-gate tests (ordering, dedupe, cross-node, offline sync, gap repair, membership) | 6 of 6 passing |

## Release recording
Playwright videos of the critical flows on the real local stack. The cross-node scenario puts one user's socket on each of two API replicas (Docker Compose). The AI summary in the video comes from an offline stand-in, not a real model.

## Known limits
- **Not deployed.** The Helm chart and Terraform are validated, but have not been applied: the chart needs Nuzul's Redis, Kafka and Keycloak on the cluster. There is no public demo, and cross-node delivery has not been shown on k3s.
- **Load target not met.** The target is 2 000 sockets and 1 000 messages/s with ack p99 < 200 ms and delivery p99 < 500 ms. In the reported runs, one replica on a laptop held 2 000 sockets, but at 100 messages/s ack p99 was 291 ms and delivery p99 was 608 ms. At 1 000 messages/s it was overloaded: many sends were not acknowledged before the test ended. [Full report](https://github.com/rhorba/hdra/blob/v1.0.0/docs/load-test-hdra.md).
- **API only, not in the web app yet:** creating a group and managing its members, the admin's feature flags, online / last seen, and the typing indicator.
- The web app is in English only; French was planned.
- Message bodies are encrypted on the server, not end to end: the AI summary needs to read them.
- No calls, stories, native apps or push notifications.
