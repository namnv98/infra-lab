#!/usr/bin/env bash
# Cập nhật tag image của một app trong một môi trường của repo GitOps (envs/<env>/<app>.yaml).
#   ci/update-gitops.sh <env> push   → commit thẳng lên main (staging: Argo CD tự deploy)
#   ci/update-gitops.sh <env> mr     → đẩy nhánh promote/<env>-<tag> + tạo Merge Request (production: người duyệt merge)
# Gọi qua vars/gitopsUpdate.groovy. Cần env: APP_NAME, TAG, GITOPS_REPO, GITOPS_KEY (SSH key có quyền ghi repo GitOps; gitlab.com phải có trong known_hosts).
set -euo pipefail
ENV_NAME=$1 MODE=$2
: "${APP_NAME:?}" "${TAG:?}" "${GITOPS_REPO:?}" "${GITOPS_KEY:?}"
export GIT_SSH_COMMAND="ssh -i $GITOPS_KEY -o IdentitiesOnly=yes -o BatchMode=yes"

WORK=$(mktemp -d); trap 'rm -rf "$WORK"' EXIT
git clone -q --depth 20 "$GITOPS_REPO" "$WORK/gitops"
cd "$WORK/gitops"
git config user.name  "Jenkins CI"
git config user.email "jenkins@ci.local"

# KIND=image (mặc định): image tag trong envs/<env>/<app>.yaml
# KIND=chart            : version chart (targetRevision ngay sau "chart: <app>") trong argocd/<app>-<env>.yaml
case ${KIND:-image} in
  image)
    VALUES="envs/$ENV_NAME/$APP_NAME.yaml"
    [[ -f $VALUES ]] || { echo "Không có $VALUES"; exit 1; }
    CURRENT=$(sed -nE 's/^  tag: "?([^"]*)"?$/\1/p' "$VALUES")
    WHAT="$APP_NAME" ;;
  chart)
    VALUES="argocd/$APP_NAME-$ENV_NAME.yaml"
    [[ -f $VALUES ]] || { echo "Không có $VALUES — chart $APP_NAME không gắn với Application nào ở $ENV_NAME, bỏ qua"; exit 0; }
    CURRENT=$(sed -nE "/^      chart: $APP_NAME\$/,/targetRevision:/ s/^      targetRevision: (.*)$/\1/p" "$VALUES")
    WHAT="chart $APP_NAME" ;;
  *) echo "KIND phải là image | chart"; exit 1 ;;
esac
if [[ $CURRENT == "$TAG" ]]; then
  echo "$ENV_NAME đã ở $WHAT $TAG — không làm gì"; exit 0
fi
if [[ ${KIND:-image} == chart ]]; then
  sed -i -E "/^      chart: $APP_NAME\$/,/targetRevision:/ s/^(      targetRevision: ).*/\1$TAG/" "$VALUES"
else
  sed -i -E "s/^  tag: .*/  tag: \"$TAG\"/" "$VALUES"
fi
git add "$VALUES"
MSG="$ENV_NAME: $WHAT $CURRENT → $TAG"

case $MODE in
  push)
    git commit -q -m "$MSG"
    # Nhiều service build song song cùng đẩy lên main → bị từ chối thì rebase lên bản mới rồi đẩy lại
    for i in 1 2 3 4 5; do
      git push -q origin HEAD:main && break
      [[ $i == 5 ]] && { echo "Đẩy lên main thất bại sau 5 lần"; exit 1; }
      echo "main đã đổi, rebase và thử lại ($i)"; sleep $((i * 2))
      git pull -q --rebase origin main
    done
    echo "Đã cập nhật $ENV_NAME → $TAG (Argo CD sẽ tự sync)" ;;
  mr)
    SUFFIX=""; [[ ${KIND:-image} == chart ]] && SUFFIX="-chart"
    BRANCH="promote/$ENV_NAME-$APP_NAME$SUFFIX-$TAG"
    # Build lại cùng commit → nhánh promote (và MR) đã có → không làm gì
    if git ls-remote --exit-code --heads origin "$BRANCH" >/dev/null; then
      echo "MR $BRANCH đã có — không tạo lại"; exit 0
    fi
    git checkout -q -b "$BRANCH"
    git commit -q -m "$MSG"
    # GitLab push options: tạo MR ngay khi push (không cần API token)
    git push -q origin "$BRANCH" \
      -o merge_request.create -o merge_request.target=main \
      -o merge_request.remove_source_branch \
      -o "merge_request.title=Promote $MSG" \
      -o "merge_request.description=$WHAT $TAG đã chạy trên staging. Merge để deploy $ENV_NAME."
    echo "Đã mở MR $BRANCH → main (merge để deploy $ENV_NAME)" ;;
  *) echo "MODE phải là push | mr"; exit 1 ;;
esac
