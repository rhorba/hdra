# deploy/: Hdra on the shared k3s node

Story 6.1. Everything here is synced by Argo CD from `main`; nothing is applied by hand except the root Application
and the Secrets below.

| Path | What | Sync |
|---|---|---|
| `argocd/root.yaml` | App of apps `hdra-root` (applied once by hand) | automated |
| `argocd/apps/platform.yaml` → `platform/` | MongoDB 7: StatefulSet, one-member replica set `rs0`, auth + keyfile, NetworkPolicy | **manual**, wave -1 |
| `argocd/apps/hdra.yaml` → `helm/hdra` + `values-prod.yaml` | API × 2, web × 2, Services, PDBs, Ingress, NetworkPolicies | **manual**, wave 0 |

Redis, Kafka, Keycloak, cert-manager, Traefik and Argo CD itself are **Nuzul's** (`../nuzul/deploy`), on the same node.
Hdra uses its own Redis DB index (`/1`), its own Kafka topic (`hdra.chat.messages`) and its own Keycloak realm (`hdra`).
Nuzul's NetworkPolicies must admit the `hdra` namespace's API pods: that change lives in the Nuzul repository
(branch `feature/hdra-shared-infra`), and it is merged and synced there **before** the first Hdra sync.

## Before the first sync

Secret values are created by hand in the cluster and never committed. **Use hex or base64url values for the Mongo
credentials**: they are placed in the connection string unescaped.

```bash
kubectl create namespace hdra

# MongoDB: root (used only by the rs-init Job), the API's own user, and the replica set keyfile
kubectl -n hdra create secret generic hdra-mongo \
  --from-literal=root-username=root \
  --from-literal=root-password="$(openssl rand -hex 24)" \
  --from-literal=app-username=hdra \
  --from-literal=app-password="$(openssl rand -hex 24)" \
  --from-literal=keyfile="$(openssl rand -base64 756 | tr -d '\n')"

# The API: message-body master key (security doc §5) and, when they exist, AWS and AI keys
kubectl -n hdra create secret generic hdra-app \
  --from-literal=master-key="$(openssl rand -base64 32)"
# later, without recreating: kubectl -n hdra patch secret hdra-app --type merge -p '{"stringData":{"ai-api-key":"..."}}'
```

**Back up `master-key` outside the cluster.** Without it every stored message body is unreadable (security doc §5).

Optional keys of `hdra-app`: `master-key-previous` (rotation only), `aws-access-key-id` and `aws-secret-access-key`
(story 6.2 creates the IAM user; until then presign and thumbnails fail, chat works), `ai-api-key`.

### Keycloak realm

`deploy/keycloak/realm-hdra.json` is the **local** realm (demo users, localhost URIs): never import it into
production. In Nuzul's Keycloak (`https://auth.nuzul.example`), create the realm `hdra` by hand, like Nuzul's own
production realm: the public client `hdra-web` (standard flow + PKCE S256, redirect URI and web origin
`https://hdra.example`), the bearer-only client `hdra-api` and the audience mapper adding it to `hdra-web` tokens, the realm role `platform-admin`, and no demo
users.

## First deploy

1. Nuzul's root is synced and healthy, including the shared-infra change above.
2. Push to `main`: CI pushes `ghcr.io/rhorba/hdra-api:<sha>` and `hdra-web:<sha>` (job `images`).
3. Open a PR setting both `image.tag` values in `helm/hdra/values-prod.yaml` to that SHA. The chart refuses to render
   production with an empty tag (`global.requirePinnedTags`), so Argo CD shows an error until this is merged.
4. `kubectl apply -n argocd -f deploy/argocd/root.yaml`
5. Sync `hdra-platform`. Its PostSync Job `hdra-mongo-rs-init` initiates the replica set (retries until mongod is up;
   it does nothing on later syncs).
6. Sync `hdra`. The API runs its migrations at start (ADR-7); the startup probe allows 5 minutes.

## Releasing

A PR bumps both tags in `values-prod.yaml` to a SHA that CI pushed from `main`. After the merge, Argo CD shows `hdra`
OutOfSync; an operator syncs it (the prod approval step). There is no bot commit: CI holds no write token.

Rollout (story 6.1 drain): `maxUnavailable: 0`, so a new pod is ready before an old one stops. The old pod's
`preStop` waits 10 s for Traefik to drop it, then on SIGTERM the gateway refuses new sockets and closes open ones
with **4503 "server restarting"**. Clients reconnect with backoff to another replica and catch up through sync
(seq gaps are legal). Open REST calls finish under Spring's graceful shutdown. The grace period (45 s) covers all three.

## AI summaries

`values-prod.yaml` runs `AI_PROVIDER: ollama` with no Ollama reachable: the app starts and summaries answer 503.
`anthropic` or `openai` **without** `ai-api-key` in `hdra-app` refuses to start (story 5.2). Patch the key in
first, then switch the provider by PR.

## Checks

`bash deploy/validate.sh` (needs `helm` and `kubeconform`) runs the same checks as CI job `deploy`: helm lint and
kubeconform of both value sets, kubeconform of `platform/` and `argocd/`, and the unpinned-tag refusal. CI then runs
a Trivy config scan of this directory at HIGH and up.

### Accepted scan findings

| Finding | Where | Why accepted |
|---|---|---|
| KSV-0109 (HIGH, ignored in `.trivyignore.yaml`) | `platform/mongo.yaml` | False positive: the init script's `pwd` field reads an env var |
| KSV-0011 (LOW) no CPU limit | all containers | One shared node: CPU limits only throttle; requests set |
| KSV-0020 / 0021 (LOW) uid/gid ≤ 10000 | api 1000, web 101, mongo 999 | The images' own users; non-root, no privilege escalation, all capabilities dropped |
| KSV-0110 (LOW) default namespace | chart templates | Only in a bare render: Argo CD installs into `hdra` |
| KSV-0125 (MEDIUM) untrusted registry | api, web | GHCR, our own images, built and scanned by CI |
