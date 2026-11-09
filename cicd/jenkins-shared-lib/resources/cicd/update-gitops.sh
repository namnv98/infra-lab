#!/usr/bin/env bash
# Sửa một giá trị trong repo GitOps (envs/<env>/<app>.yaml) rồi đẩy lên — đây là cách Jenkins "deploy" (không gọi vào k8s).
#   update-gitops.sh <env> push   → commit thẳng lên main (dev, UAT: Argo CD tự sync)
#   update-gitops.sh <env> mr     → nhánh promote/<env>-<app>[-chart] + Merge Request (production; staging cho chart)
#                                   mỗi env + app chỉ MỘT MR: bản mới đè lên MR đang mở (không để MR cũ bị merge nhầm)
# KIND=image (mặc định) sửa image.tag, KIND=chart sửa chartVersion — chỉ đúng khoá đó, giữ nguyên phần còn lại của file.
# Gọi qua vars/gitopsUpdate.groovy. Cần env: APP_NAME, TAG, GITOPS_REPO, GITOPS_KEY (SSH key có quyền ghi repo GitOps; gitlab.com phải có trong known_hosts).
set -euo pipefail
ENV_NAME=$1 MODE=$2
: "${APP_NAME:?}" "${TAG:?}" "${GITOPS_REPO:?}" "${GITOPS_KEY:?}"
export GIT_SSH_COMMAND="ssh -i $GITOPS_KEY -o IdentitiesOnly=yes -o BatchMode=yes"

WORK=$(mktemp -d); trap 'rm -rf "$WORK"' EXIT
git clone -q --depth 1 "$GITOPS_REPO" "$WORK/gitops"
cd "$WORK/gitops"
git config user.name  "Jenkins CI"
git config user.email "jenkins@ci.local"

# Sửa đúng một khoá YAML, giữ nguyên định dạng / comment còn lại của file:
#   KIND=image : image.tag    (dòng "  tag:" nằm trong khối "image:" ở cấp đầu)
#   KIND=chart : chartVersion (cấp đầu)
# Không thấy khoá, hoặc thấy nhiều hơn một → lỗi (không đoán).
yaml_key() {   # yaml_key get|set <file> <image.tag|chartVersion> [value]
  awk -v op="$1" -v key="$3" -v val="${4:-}" '
    function value(line) { sub(/^[^:]*:[[:space:]]*/, "", line); sub(/[[:space:]]+#.*$/, "", line); gsub(/"/, "", line); return line }
    /^[^[:space:]#]/ { block = $0; sub(/:.*/, "", block) }                      # khoá cấp đầu hiện tại
    (key == "chartVersion" && /^chartVersion:/) || (key == "image.tag" && block == "image" && /^  tag:/) {
      n++
      if (op == "get") { print value($0); next }
      comment = ""; if (match($0, /[[:space:]]+#.*$/)) comment = substr($0, RSTART)
      if (key == "chartVersion") print "chartVersion: " val comment; else print "  tag: \"" val "\"" comment
      next
    }
    op == "set" { print }
    END { if (n != 1) { print "cần đúng 1 khoá " key ", thấy " n+0 > "/dev/stderr"; exit 3 } }' "$2"
}

VALUES="envs/$ENV_NAME/$APP_NAME.yaml"
case ${KIND:-image} in
  image) KEY=image.tag;    WHAT="$APP_NAME";       [[ -f $VALUES ]] || { echo "Không có $VALUES"; exit 1; } ;;
  chart) KEY=chartVersion; WHAT="chart $APP_NAME"; [[ -f $VALUES ]] || { echo "Không có $VALUES — chart $APP_NAME chưa được dùng ở $ENV_NAME, bỏ qua"; exit 0; } ;;
  *) echo "KIND phải là image | chart"; exit 1 ;;
esac
CURRENT=$(yaml_key get "$VALUES" "$KEY") || { echo "$VALUES: không đọc được $KEY"; exit 1; }
if [[ $CURRENT == "$TAG" ]]; then
  echo "$ENV_NAME đã ở $WHAT $TAG — không làm gì"; exit 0
fi
yaml_key set "$VALUES" "$KEY" "$TAG" > "$VALUES.new" && mv "$VALUES.new" "$VALUES"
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
