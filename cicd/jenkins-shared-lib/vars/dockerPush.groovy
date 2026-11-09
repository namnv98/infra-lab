/**
 * Push image lên registry (đăng nhập bằng credential username/password của Jenkins, DOCKER_CONFIG riêng của build).
 *   dockerPush(image: '10.50.16.3:8082/demo-app', tag: 'abc123', credentialsId: 'nexus-ci')
 * registry mặc định = phần trước dấu '/' đầu tiên của image.
 */
def call(Map cfg) {
    def registry = cfg.registry ?: cfg.image.tokenize('/')[0]
    withRegistryLogin(registry: registry, credentialsId: cfg.credentialsId) {
        withEnv(["REF=${cfg.image}:${cfg.tag}"]) {
            sh 'docker push "$REF"'
        }
    }
}
