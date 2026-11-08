#!/usr/bin/env bash
# Mã hoá secret cho một service ở một môi trường — KHÔNG cần quyền vào cụm, chỉ cần public cert.
#   scripts/seal.sh <env> <service> KEY            # giá trị nhập ẩn từ bàn phím
#   printf '%s' "$VALUE" | scripts/seal.sh <env> <service> KEY    # hoặc từ stdin
# In ra dòng YAML để dán vào envs/<env>/<service>.yaml dưới khoá "secrets:".
# Bản mã hoá gắn với Secret "<service>-secret" trong namespace "demo-<env>": chép sang môi trường khác sẽ không giải mã được.
set -euo pipefail
cd "$(dirname "$0")/.."
[[ $# -eq 3 ]] || { sed -n '2,6p' "$0"; exit 1; }
ENV_NAME=$1 SVC=$2 KEY=$3
[[ -f envs/$ENV_NAME/$SVC.yaml ]] || { echo "Không có envs/$ENV_NAME/$SVC.yaml"; exit 1; }
command -v kubeseal >/dev/null || { echo "Cần kubeseal (https://github.com/bitnami-labs/sealed-secrets/releases, bản khớp controller v0.40.0)"; exit 1; }
if [[ -t 0 ]]; then read -rsp "Giá trị $KEY: " VALUE; echo >&2; else VALUE=$(cat); fi
[[ -n $VALUE ]] || { echo "Giá trị rỗng"; exit 1; }
CIPHER=$(printf '%s' "$VALUE" | kubeseal --raw --cert sealed-secrets-pub-cert.pem --scope strict \
          --namespace "demo-$ENV_NAME" --name "$SVC-secret" --from-file=/dev/stdin)
echo "Dán vào envs/$ENV_NAME/$SVC.yaml:" >&2
echo "secrets:"
echo "  $KEY: \"$CIPHER\""
