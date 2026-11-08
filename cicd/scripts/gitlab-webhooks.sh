#!/usr/bin/env bash
# Tạo / cập nhật webhook GitLab cho luồng CI/CD (chạy lại bao nhiêu lần cũng được).
#   repo code  (demo-backend, demo-frontend, demo-lib, helm-charts) -> Jenkins  /git/notifyCommit  (push + tag)
#   demo-gitops                                                     -> Argo CD  /api/webhook       (push)
# Cần (trong ~/.cicd/, quyền 600):
#   gitlab_token             personal access token GitLab, scope "api"
#   jenkins_notify_token     token notifyCommit của git plugin (Jenkins: Manage > Security > Git plugin notifyCommit access tokens)
#   argocd_webhook_secret    trùng với webhook.gitlab.secret trong secret argocd/argocd-secret
set -euo pipefail
GROUP=${GROUP:-namnv-group1}
JENKINS=${JENKINS:-http://34.101.197.45:8080}
ARGOCD=${ARGOCD:-http://34.124.251.119:32080}
API=https://gitlab.com/api/v4
GL_TOKEN=$(cat ~/.cicd/gitlab_token)
NOTIFY=$(cat ~/.cicd/jenkins_notify_token)
ARGO_SECRET=$(cat ~/.cicd/argocd_webhook_secret)

gl() { curl -sf -H "PRIVATE-TOKEN: $GL_TOKEN" "$@"; }

# hook <repo> <url> <secret-token|""> <tag_push true|false>
hook() {
  local repo=$1 url=$2 secret=$3 tags=$4 pid base
  pid=$(gl "$API/projects/$(printf %s "$GROUP/$repo" | sed 's#/#%2F#g')" | python3 -c 'import json,sys;print(json.load(sys.stdin)["id"])')
  base=${url%%\?*}
  # xoá hook cũ cùng đích (để không bị trùng khi chạy lại)
  for id in $(gl "$API/projects/$pid/hooks" | python3 -c 'import json,sys
for h in json.load(sys.stdin):
    if h["url"].split("?")[0]==sys.argv[1]: print(h["id"])' "$base"); do
    gl -X DELETE "$API/projects/$pid/hooks/$id" >/dev/null
  done
  gl -X POST "$API/projects/$pid/hooks" \
     --data-urlencode "url=$url" ${secret:+--data-urlencode "token=$secret"} \
     -d push_events=true -d tag_push_events=$tags -d merge_requests_events=false \
     -d enable_ssl_verification=false >/dev/null
  echo "$repo -> $base"
}

for r in demo-backend demo-frontend demo-lib helm-charts; do
  hook "$r" "$JENKINS/git/notifyCommit?url=git@gitlab.com:$GROUP/$r.git&token=$NOTIFY" "" true
done
hook demo-gitops "$ARGOCD/api/webhook" "$ARGO_SECRET" false
