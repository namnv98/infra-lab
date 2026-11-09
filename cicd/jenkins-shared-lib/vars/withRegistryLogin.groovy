/**
 * Đăng nhập Docker registry trong một DOCKER_CONFIG tạm riêng của build rồi chạy body.
 * Không đụng ~/.docker/config.json chung → các build song song không logout lẫn nhau; xoá thông tin đăng nhập khi xong.
 *   withRegistryLogin(registry: '10.50.16.3:8082', credentialsId: 'nexus-ci') { sh 'docker push ...' }
 */
def call(Map cfg, Closure body) {
    def dir = "${env.WORKSPACE}@tmp/docker-config-${env.BUILD_NUMBER}"
    withCredentials([usernamePassword(credentialsId: cfg.credentialsId, usernameVariable: 'REG_USER', passwordVariable: 'REG_PASS')]) {
        withEnv(["DOCKER_CONFIG=${dir}", "REG=${cfg.registry}"]) {
            try {
                sh 'mkdir -p "$DOCKER_CONFIG" && echo "$REG_PASS" | docker login "$REG" -u "$REG_USER" --password-stdin >/dev/null'
                body()
            } finally {
                sh 'rm -rf "$DOCKER_CONFIG"'
            }
        }
    }
}
