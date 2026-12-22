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
  --from-literal=backup-username=backup \
  --from-literal=backup-password="$(openssl rand -hex 24)" \
  --from-literal=keyfile="$(openssl rand -base64 756 | tr -d '\n')"

# The API: message-body master key (security doc §5) and, when they exist, AWS and AI keys
kubectl -n hdra create secret generic hdra-app \
  --from-literal=master-key="$(openssl rand -base64 32)"
# later, without recreating: kubectl -n hdra patch secret hdra-app --type merge -p '{"stringData":{"ai-api-key":"..."}}'
```

**Back up `master-key` outside the cluster.** Without it every stored message body is unreadable (security doc §5).

Optional keys of `hdra-app`: `master-key-previous` (rotation only), `aws-access-key-id` and `aws-secret-access-key`
(IAM user `hdra-app`, see "Media"; until then presign and thumbnails fail, chat works), `cdn-private-key`, `ai-api-key`.

`backup-username` and `backup-password` of `hdra-mongo`: the rs-init Job creates that read-only user (built-in role
`backup`) on its next run. A Secret made without them still syncs; there is just no backup user. To add them later:
`kubectl -n hdra patch secret hdra-mongo --type merge -p '{"stringData":{"backup-username":"backup","backup-password":"<hex>"}}'`,
then sync `hdra-platform` (the PostSync Job runs again).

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

## Media (S3 and CloudFront, story 6.2)

`infra/terraform/README.md` creates the bucket, the CDN and the IAM user `hdra-app`, and the signing key pair. Then:

```bash
kubectl -n hdra patch secret hdra-app --type merge -p "$(jq -n \
  --arg id "<hdra-app access key id>" --arg secret "<hdra-app secret access key>" \
  --rawfile pem cdn-private-key.pem \
  '{stringData: {"aws-access-key-id": $id, "aws-secret-access-key": $secret, "cdn-private-key": $pem}}')"
```

By PR, in `values-prod.yaml`, from the Terraform outputs: `api.env.S3_BUCKET` (`media_bucket`), `api.env.CDN_BASE_URL`
(`cdn_base_url`), `api.env.CDN_KEY_PAIR_ID` (`cdn_key_pair_id`), `web.env.HDRA_WEB_MEDIA_ORIGIN`
(`media_upload_origin`) and `web.env.HDRA_WEB_CDN_ORIGIN` (`cdn_base_url`). The three API settings go together: the
API refuses to start with only some of them, a base that is not `https://host`, or a key that is not PKCS#8 RSA
(OpenSSL 3's `genrsa` writes PKCS#8; older ones: `openssl pkcs8 -topk8 -nocrypt`). The PEM must keep real newlines,
which `--rawfile` does. Without a CDN, views stay S3 presigned GETs.

Check: send an image, open it, and see the `<img>` load from `*.cloudfront.net` with `Expires`, `Signature` and
`Key-Pair-Id`; the same URL with the `Signature` changed answers 403.

## Backups (story 6.2)

`platform/mongo-backup.yaml`: at 02:15 UTC, `mongodump --oplog --gzip` of the whole instance as the read-only
`backup` user, uploaded to `s3://hdra-backups-<suffix>/mongodump/<time>.archive.gz` by the write-only IAM user
`hdra-backup`. S3 keeps 30 days. The dump holds message bodies encrypted: **restoring needs the master key** from its
separate backup (security doc §5). It ships suspended.

1. `aws iam create-access-key --user-name hdra-backup`, then
   ```bash
   kubectl -n hdra create secret generic hdra-backup \
     --from-literal=bucket=<backups_bucket output> \
     --from-literal=aws-access-key-id=<id> --from-literal=aws-secret-access-key=<secret>
   ```
2. `hdra-mongo` has `backup-username` and `backup-password` (see above), and the rs-init Job's log says
   `backup user created` or `backup user exists`.
3. By PR: `suspend: false` in `platform/mongo-backup.yaml`, then sync `hdra-platform`.
4. First dump now instead of at 02:15: `kubectl -n hdra create job --from=cronjob/hdra-mongo-backup backup-first`,
   then `kubectl -n hdra logs job/backup-first -c upload` shows `uploaded mongodump/<time>.archive.gz (<n> bytes)`.

A failed run leaves a failed Job (`kubectl -n hdra get jobs -l app.kubernetes.io/name=mongo-backup`); the last three
of each are kept.

### Restore drill (do it once after the first dump, then after any Mongo upgrade)

Into a scratch namespace, never over production. Use an operator's own AWS credentials: the backup user cannot read.

```bash
aws s3 cp s3://<backups bucket>/mongodump/<time>.archive.gz ./hdra.archive.gz
kubectl create namespace hdra-restore
kubectl -n hdra-restore run mongo --image=mongo:7.0 --port=27017      # no auth: scratch only
kubectl -n hdra-restore wait --for=condition=Ready pod/mongo
kubectl -n hdra-restore cp ./hdra.archive.gz mongo:/tmp/hdra.archive.gz
kubectl -n hdra-restore exec mongo -- mongorestore --gzip --archive=/tmp/hdra.archive.gz --oplogReplay
kubectl -n hdra-restore exec mongo -- mongosh --quiet --eval \
  'const d=db.getSiblingDB("hdra"); printjson({messages: d.messages.estimatedDocumentCount(), conversations: d.conversations.estimatedDocumentCount()})'
kubectl delete namespace hdra-restore
```

Compare the counts with production, record the date, dump name, time to restore and counts in `.logs/activity.md`.
`--oplogReplay` restores the whole archive and refuses `--nsInclude`/`--nsExclude`. A production restore is the same
`mongorestore` against `hdra-mongo-0` with `--drop`, as the root user, with the API scaled to 0.

Tested locally on 2026-12-21 (mongo 7.0, keyfile + auth replica set): backup user dump, write refused for that user,
restore with `--oplogReplay`, counts, sequence numbers and indexes equal.

## Observability (story 6.3)

Prometheus, Grafana, Loki, Tempo and Alloy are Nuzul's (its `deploy/argocd/apps/monitoring.yaml`, namespace
`monitoring`). `values-prod.yaml` plugs Hdra in; there is no Secret and no new pod:

- **Metrics**: `monitoring.enabled` renders a ServiceMonitor (`/actuator/prometheus`, every 30 s, in-cluster only)
  and lets the `monitoring` namespace through the API's NetworkPolicy.
- **Dashboard** "Hdra API": ConfigMap `hdra-dashboards`, loaded by Grafana's sidecar. Source:
  `helm/hdra/files/dashboards/hdra-api.json`; edits made in Grafana are lost, so export them back to that file.
- **Traces**: OTLP to `alloy.monitoring.svc:4318`, then Tempo; `TRACING_SAMPLE` keeps one in ten. Without
  `MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT` nothing is exported.
- **Logs**: Alloy tails namespace `hdra` once Nuzul's change is merged and synced there. In Grafana, Explore → Loki,
  `{namespace="hdra", app="api"}`; a line's trace id links to Tempo.

Order: Nuzul's monitoring stack first (the ServiceMonitor CRD must exist or the `hdra` sync fails), then an image tag
that contains story 6.3 (older images have no `/actuator/prometheus`), then sync `hdra`.

Check: `kubectl -n monitoring port-forward svc/kube-prometheus-stack-prometheus 9090`, and `ws_connections` returns
one series per API pod.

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
| KSV-0020 / 0021 (LOW) uid/gid ≤ 10000 | api 1000, web 101, mongo and backup 999 | The images' own users; non-root, no privilege escalation, all capabilities dropped |
| KSV-0110 (LOW) default namespace | chart templates | Only in a bare render: Argo CD installs into `hdra` |
| KSV-0125 (MEDIUM) untrusted registry | api, web, backup upload | GHCR, our own images, built and scanned by CI; `amazon/aws-cli`, AWS's official image, pinned |
