{{- define "web-lib.service" -}}
apiVersion: v1
kind: Service
metadata:
  name: {{ .Values.name }}
  labels: {{- include "web-lib.labels" . | nindent 4 }}
spec:
  selector: {{- include "web-lib.selector" . | nindent 4 }}
  ports:
    - { name: http, port: {{ .Values.service.port }}, targetPort: http }
{{- end }}
