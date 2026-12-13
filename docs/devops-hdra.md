# DevOps / DevSecOps: Hdra

Owner: DevOps · Status: DRAFT

## CI (GitHub Actions)
The same shape as Nuzul: `./mvnw verify` + JaCoCo → SonarCloud gate; `web` lint/test/build; Jib + nginx images → Trivy → GHCR;
helm lint + kubeconform; terraform validate; Playwright two-user E2E on `main` with video.

## Runtime on k3s
| Component | Notes | Memory |
|---|---|---|
| hdra-app × 2 | Rolling update with `preStop` sending `reconnect` frames and a 20 s drain; readiness gate | 2 × 512 MB |
| hdra-web | nginx | 32 MB |
| MongoDB 7 | Community Operator, 1-member replica set, nightly `mongodump` to S3 | 768 MB |
| Redis, Kafka, Keycloak, observability | **Shared with Nuzul** (own topics, DB index, realm) | +128 MB |
Traefik: WebSocket upgrade passes through by default. **Spike 0.4 (2026-12-01, `spikes/0.4-ws-traefik/`)** on the shared node
(k3s v1.37.1, Traefik 3.7.13, `websecure`, no OCI load balancer in the path — clients reach Traefik on the node's public IP):
a socket with ping + echo every 25 s held 603 s with no drop (24 rounds, 94–110 ms); a socket left **silent for 600 s** still echoed.
Traefik's default `readTimeout` (60 s) does not cut upgraded connections. The 25 s ping stays (mobile NATs, future LB).
If an OCI load balancer is ever added in front, set its idle timeout ≥ 120 s and re-run the spike.

## AWS (Terraform)
S3 bucket `hdra-media-<suffix>` (private; lifecycle deletes `orphan/` after 1 day) · CloudFront with OAC and a **trusted key group** for signed URLs ·
IAM scoped to put/get on the bucket. A KMS key is optional (extension).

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
CDN_BASE_URL, CDN_KEY_PAIR_ID, CDN_PRIVATE_KEY
AI_PROVIDER (anthropic|openai|ollama), AI_API_KEY, AI_MODEL
APP_CORS_ORIGIN
SONAR_TOKEN (CI secret)
```
Local dev needs none of the real values. Needed later: an **AI provider key** (Sprint 5, or use Ollama) and the AWS account (Sprint 4/6).
