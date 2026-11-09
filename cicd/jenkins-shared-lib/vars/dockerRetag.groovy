/**
 * Gắn thêm tag cho image đã có trên registry — KHÔNG build lại (build once, promote).
 *   dockerRetag(image: '10.50.16.3:8082/demo-backend', from: 'a1b2c3d4', to: '1.4.0-rc.1', credentialsId: 'nexus-ci')
 * Image nguồn không có trên registry → dừng build (không tự build lại, để image lên UAT/prod luôn là image đã chạy ở dev).
 * Xoá cả image nguồn lẫn đích khỏi máy Jenkins sau khi xong.
 */
def call(Map cfg) {
    def registry = cfg.registry ?: cfg.image.tokenize('/')[0]
    def rc = 0
    withRegistryLogin(registry: registry, credentialsId: cfg.credentialsId) {
        withEnv(["SRC=${cfg.image}:${cfg.from}", "DST=${cfg.image}:${cfg.to}"]) {
            rc = sh(returnStatus: true, script: '''
        if docker pull -q "$SRC" >/dev/null 2>&1; then
          docker tag "$SRC" "$DST" && docker push -q "$DST" >/dev/null && echo "Đã gắn tag $DST ← $SRC (không build lại)"; r=$?
        else
          r=2
        fi
        docker image rm -f "$SRC" "$DST" >/dev/null 2>&1 || true
        exit $r
      ''')
        }
    }
    if (rc == 2) error("Không có image ${cfg.image}:${cfg.from} trên registry — commit này chưa được build ở nhánh main. Merge vào main trước rồi mới đánh tag.")
    if (rc != 0) error("Gắn tag ${cfg.to} cho ${cfg.image}:${cfg.from} thất bại")
}
