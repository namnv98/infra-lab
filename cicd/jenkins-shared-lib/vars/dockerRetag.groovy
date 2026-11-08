/**
 * Gắn thêm tag cho image đã có trên registry — KHÔNG build lại (build once, promote).
 *   dockerRetag(image: '10.50.16.3:8082/demo-backend', from: 'a1b2c3d4', to: '1.4.0-rc.1', credentialsId: 'nexus-ci')
 * Trả về true nếu image nguồn tồn tại và đã gắn tag; false nếu không tìm thấy image nguồn.
 */
def call(Map cfg) {
  def registry = cfg.registry ?: cfg.image.tokenize('/')[0]
  def rc = 0
  withCredentials([usernamePassword(credentialsId: cfg.credentialsId, usernameVariable: 'REG_USER', passwordVariable: 'REG_PASS')]) {
    withEnv(["REG=${registry}", "SRC=${cfg.image}:${cfg.from}", "DST=${cfg.image}:${cfg.to}"]) {
      rc = sh(returnStatus: true, script: '''
        echo "$REG_PASS" | docker login "$REG" -u "$REG_USER" --password-stdin >/dev/null
        if docker pull -q "$SRC" >/dev/null 2>&1; then
          docker tag "$SRC" "$DST" && docker push -q "$DST" && echo "Đã gắn tag $DST ← $SRC (không build lại)"; r=$?
        else
          echo "Không có $SRC trên registry"; r=2
        fi
        docker image rm -f "$DST" >/dev/null 2>&1; docker logout "$REG" >/dev/null 2>&1 || true
        exit $r
      ''')
    }
  }
  if (rc == 1) error("Gắn tag image thất bại")
  return rc == 0
}
