/**
 * Đăng nhập registry image công cụ (cicdConfig.toolRegistry, user Nexus CHỈ ĐỌC) rồi chạy body —
 * để `docker run <maven/helm/alpine…>` kéo được image qua Nexus mà không cần `docker login` tay trên máy Jenkins.
 *   withToolRegistry { sh 'docker run --rm 10.50.16.3:8083/alpine/helm:3.19.0 version' }
 */
def call(Closure body) {
    def c = cicdConfig()
    if (!c.toolRegistry) return body()
    withRegistryLogin(registry: c.toolRegistry, credentialsId: c.readCredentialsId) { body() }
}
