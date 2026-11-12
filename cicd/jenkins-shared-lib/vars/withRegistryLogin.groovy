/**
 * Đăng nhập Docker registry trong một DOCKER_CONFIG tạm riêng của build rồi chạy body.
 * Không đụng ~/.docker/config.json chung → các build song song không logout lẫn nhau; xoá thông tin đăng nhập khi xong.
 * Đăng nhập luôn registry image công cụ (cicdConfig.toolRegistry, user chỉ đọc) để `docker run <công cụ>` bên trong body kéo được image.
 *   withRegistryLogin(registry: '10.50.16.3:8082', credentialsId: 'nexus-ci') { sh 'docker push ...' }
 */
def call(Map cfg, Closure body) {
    def c = cicdConfig()
    def dir = "${env.WORKSPACE}@tmp/docker-config-${env.BUILD_NUMBER}-${UUID.randomUUID().toString().take(8)}"
    withCredentials([usernamePassword(credentialsId: cfg.credentialsId, usernameVariable: 'REG_USER', passwordVariable: 'REG_PASS'),
                     usernamePassword(credentialsId: c.readCredentialsId, usernameVariable: 'TOOL_USER', passwordVariable: 'TOOL_PASS')]) {
        withEnv(["DOCKER_CONFIG=${dir}", "REG=${cfg.registry}", "TOOL_REG=${c.toolRegistry ?: ''}"]) {
            try {
                sh '''mkdir -p "$DOCKER_CONFIG" && echo "$REG_PASS" | docker login "$REG" -u "$REG_USER" --password-stdin >/dev/null
                      if [ -n "$TOOL_REG" ] && [ "$TOOL_REG" != "$REG" ]; then echo "$TOOL_PASS" | docker login "$TOOL_REG" -u "$TOOL_USER" --password-stdin >/dev/null; fi'''
                body()
            } finally {
                sh 'rm -rf "$DOCKER_CONFIG"'
            }
        }
    }
}
