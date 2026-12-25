# DevOps / DevSecOps: Hdra

Owner: DevOps · Status: DRAFT

## CI (GitHub Actions)
The same shape as Nuzul: `./mvnw verify` + JaCoCo → SonarCloud gate; `web` lint/test/build; Jib + nginx images → Trivy → GHCR;
helm lint + kubeconform; Terraform (fmt, validate, `terraform test` on mock providers, tflint, Checkov; story 6.2); Playwright two-user E2E against two API replicas, with video.

## Runtime on k3s
| Component | Notes | Memory |
|---|---|---|
| hdra-app × 2 | Rolling update (`maxUnavailable: 0`): `preStop` sleeps 10 s, then the gateway closes sockets with 4503 and waits ≤ 10 s, then graceful shutdown ≤ 15 s (grace 45 s). Story 6.4: limit 1.5 GiB each, request 1400 Mi, G1; 2 000 sockets on one replica peak at 1.31 GiB, and filled the heap of the former 768 Mi (`load-test-hdra.md`). A rollout needs one more request free on the node | 2 × 1.5 GB |
| hdra-web × 2 | nginx-unprivileged, runtime `config.js` + CSP | 2 × 32 MB |
| MongoDB 7 | Plain StatefulSet (story 6.1: one member needs no operator, which would cost ~200 MB), 1-member replica set, keyfile auth, WiredTiger cache 256 MB; nightly `mongodump` to S3 (story 6.2) | 768 MB |
| Redis, Kafka, Keycloak, observability | **Shared with Nuzul** (own topics, DB index, realm) | +128 MB |
Traefik: WebSocket upgrade passes through by default. **Spike 0.4 (2026-12-01, `spikes/0.4-ws-traefik/`)** on the shared node
(k3s v1.37.1, Traefik 3.7.13, `websecure`, no OCI load balancer in the path — clients reach Traefik on the node's public IP):
a socket with ping + echo every 25 s held 603 s with no drop (24 rounds, 94–110 ms); a socket left **silent for 600 s** still echoed.
Traefik's default `readTimeout` (60 s) does not cut upgraded connections. The 25 s ping stays (mobile NATs, future LB).
If an OCI load balancer is ever added in front, set its idle timeout ≥ 120 s and re-run the spike.

Deployment (story 6.1): `deploy/` — Helm chart `helm/hdra`, `platform/mongo.yaml`, Argo CD app of apps (both apps synced
by hand), `validate.sh` = CI job `deploy`. Images go to GHCR as `:<sha>` and `:latest` from `main` (amd64 + arm64);
`values-prod.yaml` pins a SHA, bumped by PR (no bot commit). Runbook: `deploy/README.md`.

## Observability (story 6.3)
Nuzul's stack, shared (kube-prometheus-stack, Loki, Tempo, Alloy in namespace `monitoring`); Hdra adds no pod.
- **Metrics**: ServiceMonitor on the API (30 s). The six design metrics plus Boot's own; tags never hold ids or content.
- **Traces**: OTLP → Alloy → Tempo, 10 % sampled in production. One trace runs from the WebSocket send to the push on another node.
- **Logs**: Alloy → Loki, 7 days; `traceId` links a line to its trace.
- **Dashboard** `hdra-api.json` in the chart, against the targets (ack p99 200 ms, delivery p99 500 ms). Delivery ends when the frame
  is handed to the socket, so queueing behind a slow client does not show. No alert rules yet.

## AWS (Terraform, story 6.2)
`infra/terraform/`: root `bootstrap` (state bucket `hdra-tfstate-<suffix>`, KMS-encrypted, applied once with local state) and root `aws`
(remote state in that bucket, `use_lockfile`). Region eu-west-3. Runbook: `infra/terraform/README.md`; wiring into the cluster: `deploy/README.md`.

- **Media** `hdra-media-<suffix>`: private, SSE-S3, BucketOwnerEnforced, TLS-only policy, **no versioning** (a delete for everyone must
  really erase; story 4.4) and no expiry rule (the nightly orphan sweep of story 5.3 removes unsent uploads, not a lifecycle on `orphan/`).
  CORS allows only `PUT` from the web origins, for presigned uploads.
- **CloudFront**: OAC (sign always) reads `media/*` only; viewers need a URL signed by the **trusted key group** `hdra-media`
  (canned policy, 10 min). HTTPS only, GET/HEAD, CachingOptimized, nosniff/DENY/HSTS/no-referrer headers, PriceClass_100.
  The RSA key pair is made with openssl outside Terraform; only the public half is a variable.
- **Backups** `hdra-backups-<suffix>`: versioned, `prevent_destroy`, `mongodump/` expires after 30 days, old versions after 7.
- **IAM users** (the cluster is not on AWS, so keys, made by hand after apply): `hdra-app` — list the bucket, put/get/delete on `media/*`;
  `hdra-backup` — `PutObject` on `mongodump/*` only, so a leaked key cannot read or delete a backup.
- **Nightly dump**: CronJob `hdra-mongo-backup` (`deploy/platform`, 02:15 UTC, ships suspended): `mongodump --oplog --gzip` as a user
  with the built-in `backup` role, then `aws s3 cp`. Restore drill in `deploy/README.md`.

## Environment variables (CTS rule 10)
```
MONGO_URI
REDIS_URL
KAFKA_BOOTSTRAP
OIDC_ISSUER_URI, OIDC_AUDIENCE
HDRA_NODE_ID (pod name via downward API)
HDRA_MASTER_KEY (base64 32 bytes)
HDRA_MASTER_KEY_PREVIOUS (optional, base64 32 bytes; only during a master key rotation, see security doc §5)
S3_BUCKET, S3_REGION, S3_ENDPOINT, AWS_ACCESS_KEY_ID, AWS_SECRET_ACCESS_KEY
CDN_BASE_URL, CDN_KEY_PAIR_ID, CDN_PRIVATE_KEY (all three or none; none = S3 presigned view URLs. Story 6.2)
HDRA_WEB_CDN_ORIGIN (web image, optional: the CDN origin added to the CSP img-src)
Backup CronJob (Secrets, not app env): hdra-mongo backup-username/backup-password; hdra-backup bucket, aws-access-key-id, aws-secret-access-key
AI_PROVIDER (anthropic|openai|ollama), AI_API_KEY, AI_MODEL
APP_CORS_ORIGIN
MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT (optional: unset exports no traces), TRACING_SAMPLE (0 to 1, default 1.0; prod 0.1. Story 6.3)
SONAR_TOKEN (CI secret)
```
Local dev needs none of the real values. Needed later: an **AI provider key** (Sprint 5, or use Ollama) and the AWS account (Sprint 4/6).
