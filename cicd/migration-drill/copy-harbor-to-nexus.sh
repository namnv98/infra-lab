#!/usr/bin/env bash
# Chép MỌI image (mọi project / repo / tag) từ Harbor sang Nexus docker-hosted, giữ nguyên đường dẫn <project>/<repo>:<tag>
# và digest (crane copy — không build lại, không kéo về đĩa). Chạy lại nhiều lần được: tag đã có cùng digest thì bỏ qua.
#
#   HARBOR=10.50.16.2:8880 HARBOR_USER=admin HARBOR_PASS=... \
#   NEXUS=10.50.16.3:8082  NEXUS_USER=cicd   NEXUS_PASS=...  \
#   CRANE_IMAGE=10.50.16.3:8083/go-containerregistry/crane:v0.20.3 INSECURE=--insecure \
#   [TOOL_USER=ci-read TOOL_PASS=...]  (tài khoản kéo CRANE_IMAGE, mặc định = NEXUS_USER) \
#   [PROJECTS="apps other"] [DRY_RUN=1] sudo -E bash copy-harbor-to-nexus.sh
#
# HARBOR_USER cần đọc được mọi project cần chép (admin, hoặc robot cấp hệ thống có quyền pull).
# Kết quả: bảng image  digest-harbor  digest-nexus  OK/FAIL ; thoát mã 1 nếu có FAIL.
set -euo pipefail
: "${HARBOR:?}" "${HARBOR_USER:?}" "${HARBOR_PASS:?}" "${NEXUS:?}" "${NEXUS_USER:?}" "${NEXUS_PASS:?}" "${CRANE_IMAGE:?}"
INSECURE=${INSECURE:-} DRY_RUN=${DRY_RUN:-0} TOOL_USER=${TOOL_USER:-$NEXUS_USER} TOOL_PASS=${TOOL_PASS:-$NEXUS_PASS}
SCHEME=http; [ -z "$INSECURE" ] && SCHEME=https
API="$SCHEME://$HARBOR/api/v2.0"

D=$(mktemp -d); trap 'rm -rf "$D"' EXIT; chmod 700 "$D"
b64() { printf '%s:%s' "$1" "$2" | base64 -w0; }
printf '{"auths":{"%s":{"auth":"%s"},"%s":{"auth":"%s"},"%s":{"auth":"%s"}}}' \
  "$HARBOR" "$(b64 "$HARBOR_USER" "$HARBOR_PASS")" "$NEXUS" "$(b64 "$NEXUS_USER" "$NEXUS_PASS")" \
  "${CRANE_IMAGE%%/*}" "$(b64 "$TOOL_USER" "$TOOL_PASS")" > "$D/config.json"
docker image inspect "$CRANE_IMAGE" >/dev/null 2>&1 || DOCKER_CONFIG=$D docker pull -q "$CRANE_IMAGE" >/dev/null
crane() { docker run --rm -u 0 --network host -v "$D:/cfg:ro" -e DOCKER_CONFIG=/cfg "$CRANE_IMAGE" $INSECURE "$@"; }
hapi() { curl -fsS -u "$HARBOR_USER:$HARBOR_PASS" "$API$1"; }
urlenc() { python3 -c 'import sys,urllib.parse; print(urllib.parse.quote(urllib.parse.quote(sys.argv[1], safe=""), safe=""))' "$1"; }

projects=${PROJECTS:-$(hapi '/projects?page_size=100' | python3 -c 'import json,sys; print(" ".join(p["name"] for p in json.load(sys.stdin)))')}
fail=0; total=0
printf '%-55s %-14s %-14s %s\n' IMAGE HARBOR NEXUS STATUS
for p in $projects; do
  repos=$(hapi "/projects/$p/repositories?page_size=100" | python3 -c 'import json,sys; print("\n".join(r["name"] for r in json.load(sys.stdin)))')
  for r in $repos; do                              # r = <project>/<repo>
    rr=$(urlenc "${r#"$p"/}")
    tags=$(hapi "/projects/$p/repositories/$rr/artifacts?page_size=100&with_tag=true" \
           | python3 -c 'import json,sys; print("\n".join(t["name"] for a in json.load(sys.stdin) for t in (a.get("tags") or [])))')
    for t in $tags; do
      total=$((total+1)); src="$HARBOR/$r:$t"; dst="$NEXUS/$r:$t"
      hd=$(crane digest "$src" 2>/dev/null || echo "-")
      nd=$(crane digest "$dst" 2>/dev/null || echo "-")
      if [ "$hd" != "$nd" ] && [ "$DRY_RUN" != 1 ]; then
        crane copy "$src" "$dst" >/dev/null 2>&1 || true
        nd=$(crane digest "$dst" 2>/dev/null || echo "-")
      fi
      st=OK; [ "$hd" = "$nd" ] && [ "$hd" != "-" ] || { st=FAIL; [ "$DRY_RUN" = 1 ] && st=TODO; fail=$((fail+1)); }
      printf '%-55s %-14s %-14s %s\n' "$r:$t" "${hd:7:12}" "${nd:7:12}" "$st"
    done
  done
done
echo "Tổng $total tag, chưa khớp: $fail"
[ "$fail" = 0 ] || [ "$DRY_RUN" = 1 ] || exit 1
