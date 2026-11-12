#!/bin/bash
# Kiểm tra repo GitOps trước khi Argo CD dùng: render từng envs/<env>/<svc>.yaml ĐÚNG như Argo CD làm.
#   1. có chartVersion, chart <svc>-<version> có trên Nexus helm-hosted
#   2. helm template <svc> <chart> -f envs/<env>/<svc>.yaml --namespace <prefix><env>   (YAML hỏng, thiếu giá trị → lỗi)
#   3. kubeconform: manifest sinh ra hợp lệ với schema Kubernetes (CRD không có schema → bỏ qua)
#   4. mọi image thuộc registry nội bộ trong manifest phải tồn tại trên registry (crane digest)
# Gọi qua vars/gitopsValidate.groovy. Cần env: NEXUS_URL NEXUS_USER NEXUS_PASS REGISTRY NAMESPACE_PREFIX
#   HELM_IMAGE KUBECONFORM_IMAGE CRANE_IMAGE INSECURE DOCKER_CONFIG (đã docker login registry).
set -uo pipefail
OUT=$(mktemp -d); trap 'rm -rf "$OUT"' EXIT
helm()        { docker run --rm -u "$(id -u):$(id -g)" -e HOME=/tmp -v "$PWD:/w:ro" -v "$OUT:/out" -w /w "$HELM_IMAGE" "$@"; }
kubeconform() { docker run --rm -u "$(id -u):$(id -g)" -v "$OUT:/out" -v kubeconform-cache:/cache "$KUBECONFORM_IMAGE" "$@"; }
crane()       { docker run --rm --network host -u "$(id -u):$(id -g)" -v "$DOCKER_CONFIG:/cfg:ro" -e DOCKER_CONFIG=/cfg "$CRANE_IMAGE" "$@"; }
docker volume create kubeconform-cache >/dev/null
docker run --rm -v kubeconform-cache:/cache "$ALPINE_IMAGE" chown "$(id -u):$(id -g)" /cache

files=(envs/*/*.yaml)
[[ -e ${files[0]} ]] || { echo "Không có file envs/<env>/<svc>.yaml nào"; exit 1; }
total=0 failed=0
declare -A seen_image   # image đã kiểm tra (nhiều env dùng chung)

for f in "${files[@]}"; do
  total=$((total + 1))
  env=$(basename "$(dirname "$f")"); svc=$(basename "$f" .yaml); errs=()
  ver=$(sed -nE 's/^chartVersion:[[:space:]]*"?([^"#[:space:]]+)"?.*$/\1/p' "$f" | head -1)
  if [[ -z $ver ]]; then
    errs+=("thiếu chartVersion")
  else
    tgz="$svc-$ver.tgz"
    if [[ ! -f $OUT/$tgz ]] && ! curl -sf -u "$NEXUS_USER:$NEXUS_PASS" -o "$OUT/$tgz" "$NEXUS_URL/repository/helm-hosted/$tgz"; then
      errs+=("chart $svc $ver không có trên Nexus helm-hosted")
    elif ! helm template "$svc" "/out/$tgz" -f "$f" --namespace "$NAMESPACE_PREFIX$env" > "$OUT/$env-$svc.yaml" 2> "$OUT/err"; then
      errs+=("helm template lỗi: $(tr '\n' ' ' < "$OUT/err")")
    else
      if ! kubeconform -strict -ignore-missing-schemas -cache /cache -summary "/out/$env-$svc.yaml" > "$OUT/kc" 2>&1; then
        errs+=("manifest không hợp lệ: $(grep -vE '^Summary' "$OUT/kc" | tr '\n' ' ')")
      fi
      for img in $(sed -nE 's/^[[:space:]]*(- )?image:[[:space:]]*"?([^"[:space:]]+)"?.*$/\2/p' "$OUT/$env-$svc.yaml" | sort -u); do
        [[ $img == "$REGISTRY"/* ]] || continue
        if [[ -z ${seen_image[$img]:-} ]]; then
          crane digest $INSECURE "$img" > /dev/null 2> "$OUT/err" && seen_image[$img]=ok || seen_image[$img]="$(tail -1 "$OUT/err")"
        fi
        [[ ${seen_image[$img]} == ok ]] || errs+=("image $img không có trên registry (${seen_image[$img]})")
      done
    fi
  fi
  if ((${#errs[@]})); then
    failed=$((failed + 1)); echo "✗ $f"; printf '    - %s\n' "${errs[@]}"
  else
    echo "✓ $f  (chart $svc $ver)"
  fi
done

echo "Kết quả: $((total - failed))/$total file hợp lệ"
((failed == 0))
