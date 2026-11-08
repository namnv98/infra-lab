/**
 * Đăng nhập registry bằng credential username/password của Jenkins rồi push image.
 *   dockerPush(image: '10.50.16.3:8082/demo-app', tag: 'abc123', credentialsId: 'nexus-ci')
 * registry mặc định = phần trước dấu '/' đầu tiên của image.
 */
def call(Map cfg) {
  def registry = cfg.registry ?: cfg.image.tokenize('/')[0]
  withCredentials([usernamePassword(credentialsId: cfg.credentialsId, usernameVariable: 'REG_USER', passwordVariable: 'REG_PASS')]) {
    withEnv(["REG=${registry}", "REF=${cfg.image}:${cfg.tag}"]) {
      sh '''
        echo "$REG_PASS" | docker login "$REG" -u "$REG_USER" --password-stdin
        docker push "$REF"
        docker logout "$REG" >/dev/null 2>&1 || true
      '''
    }
  }
}
