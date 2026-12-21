{{/* Release-scoped name of one component: <release>-api, <release>-web */}}
{{- define "hdra.name" -}}
{{- printf "%s-%s" .root.Release.Name .component | trunc 63 | trimSuffix "-" -}}
{{- end -}}

{{/* Labels every object carries */}}
{{- define "hdra.labels" -}}
helm.sh/chart: {{ printf "%s-%s" .root.Chart.Name .root.Chart.Version }}
app.kubernetes.io/part-of: hdra
app.kubernetes.io/managed-by: {{ .root.Release.Service }}
{{ include "hdra.selectorLabels" . }}
{{- end -}}

{{/* Selector labels of one component (immutable once deployed: keep them minimal) */}}
{{- define "hdra.selectorLabels" -}}
app.kubernetes.io/name: {{ .component }}
app.kubernetes.io/instance: {{ .root.Release.Name }}
{{- end -}}

{{/* image reference: repository:tag, tag defaulting to Chart.appVersion. With global.requirePinnedTags (production)
an empty tag fails the render, so a release can never run an unpinned image. */}}
{{- define "hdra.image" -}}
{{- if and .root.Values.global.requirePinnedTags (not .image.tag) -}}
{{- fail (printf "%s: pin image.tag to the commit SHA CI pushed to GHCR (deploy/README.md)" .image.repository) -}}
{{- end -}}
{{- printf "%s:%s" .image.repository (default .root.Chart.AppVersion .image.tag) -}}
{{- end -}}
