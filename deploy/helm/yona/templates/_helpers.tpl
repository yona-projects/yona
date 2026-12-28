{{/*
StatefulSet의 이름을 정한다. 인자: (list 최상위 문맥, 원래 이름, 줄인 이름).
StatefulSet 컨트롤러는 파드 레이블에 <이름>-<해시 10자>를 넣는다. 레이블 값은 63자까지라서 이름이 52자를 넘으면 파드가 만들어지지 않는다.
다만 원래 이름으로 이미 설치한 StatefulSet이 있으면 그 이름을 그대로 쓴다. 이름이 바뀌면 새 볼륨으로 시작해 데이터가 없는 것처럼 보인다.
이름이 길어 파드가 만들어진 적이 없는 StatefulSet도 구별하지 않고 그대로 둔다. 파드가 잠시 없는 것과 가려낼 수 없어서이며, 그런 설치는 deploy/README.md의 방법으로 다시 설치한다.
*/}}
{{- define "yona.statefulSetName" -}}
{{- $root := index . 0 -}}{{- $full := index . 1 -}}{{- $name := index . 2 -}}
{{- if ne $full $name -}}{{- if lookup "apps/v1" "StatefulSet" $root.Release.Namespace $full -}}{{- $name = $full -}}{{- end -}}{{- end -}}
{{ $name }}
{{- end -}}

{{- define "yona.fullname" -}}
{{- $full := .Release.Name -}}
{{- if not (contains .Chart.Name .Release.Name) -}}{{- $full = printf "%s-%s" .Release.Name .Chart.Name -}}{{- end -}}
{{- include "yona.statefulSetName" (list . ($full | trunc 63 | trimSuffix "-") ($full | trunc 52 | trimSuffix "-")) -}}
{{- end -}}

{{- define "yona.labels" -}}
app.kubernetes.io/name: {{ .Chart.Name }}
app.kubernetes.io/instance: {{ .Release.Name }}
app.kubernetes.io/version: {{ .Chart.AppVersion | quote }}
app.kubernetes.io/managed-by: {{ .Release.Service }}
helm.sh/chart: {{ printf "%s-%s" .Chart.Name .Chart.Version }}
{{- end -}}

{{- define "yona.selectorLabels" -}}
app.kubernetes.io/name: {{ .Chart.Name }}
app.kubernetes.io/instance: {{ .Release.Name }}
{{- end -}}

{{- define "yona.image" -}}
{{ .Values.image.repository }}:{{ .Values.image.tag | default .Chart.AppVersion }}
{{- end -}}

{{/*
비밀번호가 든 Secret의 이름: 기존 Secret이 있으면 그것을, 아니면 차트가 만든 것을 쓴다.
외부 데이터베이스인데 둘 다 주지 않으면 없는 Secret 때문에 파드가 시작하지 못하므로 렌더링에서 멈춘다. 같은 이름의 Secret을 직접 만들어 둔 설치는 클러스터에서 찾으면 그대로 받아들인다.
클러스터에 접속하지 않는 렌더링(helm template, Argo CD, --dry-run=client)에서는 찾을 수 없으므로 그런 설치는 database.existingSecret에 그 이름을 준다.
*/}}
{{- define "yona.dbSecretName" -}}
{{- if .Values.database.existingSecret -}}{{ .Values.database.existingSecret }}
{{- else -}}
{{- $name := printf "%s-db" (include "yona.fullname" .) -}}
{{- if and (not .Values.database.password) (ne (include "yona.bundledPostgresql" .) "true") -}}
{{- if not (lookup "v1" "Secret" .Release.Namespace $name) -}}{{- fail (printf "database.existingSecret or database.password is required when an external database (database.url) is used. If you created the Secret %s yourself, set database.existingSecret=%s" $name $name) -}}{{- end -}}
{{- end -}}
{{ $name }}
{{- end -}}
{{- end -}}

{{/*
PostgreSQL을 함께 띄우는지("true" 또는 빈 값). 접속 주소를 주면 외부 DB를 쓴다.
helm upgrade --reuse-values로 올린 예전 설치에는 postgresql 값이 없으므로 없는 경우도 받아들인다.
*/}}
{{- define "yona.bundledPostgresql" -}}
{{- if and (eq .Values.database.type "postgresql") (not .Values.database.url) (.Values.postgresql).enabled -}}true{{- end -}}
{{- end -}}

{{- define "yona.postgresqlName" -}}
{{- $base := include "yona.fullname" . -}}
{{- include "yona.statefulSetName" (list . (printf "%s-postgresql" ($base | trunc 52 | trimSuffix "-")) (printf "%s-postgresql" ($base | trunc 41 | trimSuffix "-"))) -}}
{{- end -}}

{{/* Yona 서비스의 선택자와 겹치지 않아야 한다. */}}
{{- define "yona.postgresqlSelectorLabels" -}}
app.kubernetes.io/name: {{ .Chart.Name }}-postgresql
app.kubernetes.io/instance: {{ .Release.Name }}
{{- end -}}

{{- define "yona.postgresqlImage" -}}
{{ .Values.postgresql.image.repository }}:{{ .Values.postgresql.image.tag }}
{{- end -}}

{{/* H2와 함께 띄우는 PostgreSQL이 아니면 접속 주소가 필요하다. */}}
{{- define "yona.databaseUrl" -}}
{{- if eq .Values.database.type "h2" -}}jdbc:h2:file:/data/db;DB_CLOSE_DELAY=-1
{{- else if eq (include "yona.bundledPostgresql" .) "true" -}}jdbc:postgresql://{{ include "yona.postgresqlName" . }}:5432/{{ .Values.postgresql.database }}
{{- else -}}{{ required "database.url is required unless database.type is h2 or the bundled PostgreSQL is used (database.type=postgresql, postgresql.enabled=true)" .Values.database.url }}{{- end -}}
{{- end -}}
