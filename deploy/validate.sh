#!/usr/bin/env bash
# Offline checks of the Kubernetes manifests, the same in CI (job "deploy") and locally (Git Bash or Linux):
#   1. helm lint --strict of deploy/helm/hdra with the default and the production values
#   2. helm template (both value sets) | kubeconform -strict against the Kubernetes schemas (and the ServiceMonitor CRD's)
#   3. kubeconform -strict of deploy/platform and deploy/argocd (Argo CD's CRD schema from the datreeio catalog)
#   4. the production values refuse to render when either image tag is emptied
# Needs helm and kubeconform on PATH (or HELM / KUBECONFORM set). No cluster is contacted.
set -euo pipefail

DEPLOY_DIR=$(cd "$(dirname "$0")" && pwd)
CHART="$DEPLOY_DIR/helm/hdra"
HELM=${HELM:-helm}
KUBECONFORM=${KUBECONFORM:-kubeconform}
# The shared node's k3s version (spike 0.4: v1.37.1); kubeconform's schemas lag, so validate at the newest they hold
KUBE_VERSION=${KUBE_VERSION:-1.33.0}
CRD_SCHEMAS='https://raw.githubusercontent.com/datreeio/CRDs-catalog/main/{{.Group}}/{{.ResourceKind}}_{{.ResourceAPIVersion}}.json'

log() { printf '[validate] %s\n' "$*"; }

for values in "" "values-prod.yaml"; do
  label=${values:-values.yaml}
  args=()
  [ -n "$values" ] && args=(-f "$CHART/$values")
  log "helm lint ($label)"
  "$HELM" lint --strict "$CHART" "${args[@]}"
  log "helm template ($label) | kubeconform"
  "$HELM" template hdra "$CHART" --namespace hdra --kube-version "$KUBE_VERSION" "${args[@]}" \
    | "$KUBECONFORM" -strict -summary -kubernetes-version "$KUBE_VERSION" \
        -schema-location default -schema-location "$CRD_SCHEMAS" -
done

log "kubeconform deploy/platform deploy/argocd (with CRD schemas)"
"$KUBECONFORM" -strict -summary -kubernetes-version "$KUBE_VERSION" \
  -schema-location default -schema-location "$CRD_SCHEMAS" \
  "$DEPLOY_DIR/platform" "$DEPLOY_DIR/argocd"

for component in api web; do
  log "values-prod.yaml with $component.image.tag emptied must fail"
  if out=$("$HELM" template hdra "$CHART" --kube-version "$KUBE_VERSION" -f "$CHART/values-prod.yaml" \
      --set "$component.image.tag=" 2>&1); then
    log "FAIL: rendered with an empty $component image tag"
    exit 1
  fi
  case "$out" in
    *"pin image.tag"*) ;;
    *) log "FAIL: refused for another reason: $out"; exit 1 ;;
  esac
done

log "all manifests valid"
