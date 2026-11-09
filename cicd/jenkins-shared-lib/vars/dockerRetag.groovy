/**
 * Gắn thêm tag cho image đã có trên registry — KHÔNG build lại (build once, promote).
 *   dockerRetag(image: '10.50.16.3:8082/demo-backend', from: 'a1b2c3d4', to: '1.4.0-rc.1')
 * Dùng crane: gắn tên ngay trên registry (chỉ ghi manifest), không kéo image về máy Jenkins, giữ nguyên digest.
 * Image nguồn không có → dừng build với thông báo rõ (không tự build lại); lỗi khác (mạng, quyền) → báo đúng lỗi đó.
 */
def call(Map cfg) {
    def c = cicdConfig() + cfg
    def registry = cfg.registry ?: cfg.image.tokenize('/')[0]
    def rc = 0
    withRegistryLogin(registry: registry, credentialsId: c.credentialsId ?: c.registryCredentialsId) {
        withEnv(["SRC=${cfg.image}:${cfg.from}", "DST_TAG=${cfg.to}", "CRANE_IMAGE=${c.craneImage}",
                 "INSECURE=${c.registryInsecure ? '--insecure' : ''}"]) {
            rc = sh(returnStatus: true, script: '''#!/bin/bash
                set -u   # không bật xtrace: tránh dòng "+ ..." lẫn vào kết quả crane
                crane() { docker run --rm --network host -u "$(id -u):$(id -g)" -v "$DOCKER_CONFIG:/cfg:ro" -e DOCKER_CONFIG=/cfg "$CRANE_IMAGE" "$@"; }
                err=$(mktemp); trap 'rm -f "$err"' EXIT
                if ! digest=$(crane digest $INSECURE "$SRC" 2>"$err"); then
                    cat "$err"
                    grep -qE 'MANIFEST_UNKNOWN|NAME_UNKNOWN' "$err" && exit 2 || exit 1
                fi
                crane tag $INSECURE "$SRC" "$DST_TAG" 2>"$err" || { cat "$err"; exit 1; }
                echo "Đã gắn tên $DST_TAG cho $SRC ($digest) — không build lại"
            ''')
        }
    }
    if (rc == 2) error("Không có image ${cfg.image}:${cfg.from} trên registry — commit này chưa được build ở main (hoặc nhánh hotfix/release). Merge / push nhánh đó trước rồi mới đánh tag.")
    if (rc != 0) error("Gắn tên ${cfg.to} cho ${cfg.image}:${cfg.from} thất bại (xem lỗi ở trên)")
}
