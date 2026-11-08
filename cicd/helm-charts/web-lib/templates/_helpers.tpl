{{- define "web-lib.labels" -}}
app.kubernetes.io/name: {{ .Values.name }}
app.kubernetes.io/instance: {{ .Release.Name }}
app.kubernetes.io/version: {{ .Values.image.tag | quote }}
app.kubernetes.io/part-of: demo
{{- end }}
{{- define "web-lib.selector" -}}
app.kubernetes.io/name: {{ .Values.name }}
app.kubernetes.io/instance: {{ .Release.Name }}
{{- end }}

{{/* Toàn bộ manifest của một service HTTP. Chart service: templates/app.yaml = {{ include "web-lib.all" . }} */}}
{{- define "web-lib.all" -}}
{{ include "web-lib.deployment" . }}
---
{{ include "web-lib.service" . }}
{{- if and .Values.ingress.enabled .Values.ingress.host }}
---
{{ include "web-lib.ingress" . }}
{{- end }}
{{- end }}
