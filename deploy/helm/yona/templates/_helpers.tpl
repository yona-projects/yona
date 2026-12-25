{{- define "yona.fullname" -}}
{{- if contains .Chart.Name .Release.Name -}}{{ .Release.Name | trunc 63 | trimSuffix "-" }}{{- else -}}{{ printf "%s-%s" .Release.Name .Chart.Name | trunc 63 | trimSuffix "-" }}{{- end -}}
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

{{/* 비밀번호가 든 Secret의 이름: 기존 Secret이 있으면 그것을, 아니면 차트가 만든 것을 쓴다. */}}
{{- define "yona.dbSecretName" -}}
{{- if .Values.database.existingSecret -}}{{ .Values.database.existingSecret }}{{- else -}}{{ include "yona.fullname" . }}-db{{- end -}}
{{- end -}}

{{/*
PostgreSQL을 함께 띄우는지("true" 또는 빈 값). 접속 주소를 주면 외부 DB를 쓴다.
helm upgrade --reuse-values로 올린 예전 설치에는 postgresql 값이 없으므로 없는 경우도 받아들인다.
*/}}
{{- define "yona.bundledPostgresql" -}}
{{- if and (eq .Values.database.type "postgresql") (not .Values.database.url) (.Values.postgresql).enabled -}}true{{- end -}}
{{- end -}}

{{- define "yona.postgresqlName" -}}
{{ include "yona.fullname" . | trunc 52 | trimSuffix "-" }}-postgresql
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
