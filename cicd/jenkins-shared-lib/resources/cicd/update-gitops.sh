#!/usr/bin/env bash
# Sửa một giá trị trong repo GitOps (envs/<env>/<app>.yaml) rồi đẩy lên — đây là cách Jenkins "deploy" (không gọi vào k8s).
#   update-gitops.sh <env> push   → commit thẳng lên main (dev, UAT: Argo CD tự sync)
#   update-gitops.sh <env> mr     → nhánh promote/<env>-<app>[-chart] + Merge Request (production; staging cho chart)
#                                   mỗi env + app chỉ MỘT MR: bản mới đè lên MR đang mở (không để MR cũ bị merge nhầm)
# KIND=image (mặc định) sửa dòng "  tag:", KIND=chart sửa "chartVersion:".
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
# KIND=chart            : version chart (chartVersion) trong envs/<env>/<app>.yaml (ApplicationSet đọc giá trị này)
case ${KIND:-image} in
  image)
    VALUES="envs/$ENV_NAME/$APP_NAME.yaml"
    [[ -f $VALUES ]] || { echo "Không có $VALUES"; exit 1; }
    CURRENT=$(sed -nE 's/^  tag: "?([^"]*)"?$/\1/p' "$VALUES")
    WHAT="$APP_NAME" ;;
  chart)
    VALUES="envs/$ENV_NAME/$APP_NAME.yaml"
    [[ -f $VALUES ]] || { echo "Không có $VALUES — chart $APP_NAME chưa được dùng ở $ENV_NAME, bỏ qua"; exit 0; }
    CURRENT=$(sed -nE 's/^chartVersion: "?([^"]*)"?$/\1/p' "$VALUES")
    WHAT="chart $APP_NAME" ;;
  *) echo "KIND phải là image | chart"; exit 1 ;;
esac
if [[ $CURRENT == "$TAG" ]]; then
  echo "$ENV_NAME đã ở $WHAT $TAG — không làm gì"; exit 0
fi
if [[ ${KIND:-image} == chart ]]; then
  sed -i -E "s/^chartVersion: .*/chartVersion: $TAG/" "$VALUES"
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
    BRANCH="promote/$ENV_NAME-$APP_NAME$SUFFIX"
    git checkout -q -b "$BRANCH"
    git commit -q -m "$MSG"
    ACTION="Đã mở"
    if git ls-remote --exit-code --heads origin "$BRANCH" >/dev/null; then
      git fetch -q --depth 1 origin "$BRANCH"
      if git diff --quiet FETCH_HEAD HEAD -- "$VALUES"; then
        echo "MR $BRANCH đã ở $WHAT $TAG — không làm gì"; exit 0
      fi
      ACTION="Đã cập nhật"   # MR đang mở bản cũ → đè bằng bản mới (dựng lại từ main mới nhất)
    fi
    # GitLab push options: tạo MR (hoặc cập nhật MR đang mở của nhánh này) ngay khi push, không cần API token
    git push -q --force origin "$BRANCH" \
      -o merge_request.create -o merge_request.target=main \
      -o merge_request.remove_source_branch \
      -o "merge_request.title=Promote $ENV_NAME: $WHAT $TAG" \
      -o "merge_request.description=$MSG. Merge để deploy $ENV_NAME (production: merge xong vào Argo CD bấm Sync)."
    echo "$ACTION MR $BRANCH → main: $WHAT $TAG (merge để deploy $ENV_NAME)" ;;
  *) echo "MODE phải là push | mr"; exit 1 ;;
esac
