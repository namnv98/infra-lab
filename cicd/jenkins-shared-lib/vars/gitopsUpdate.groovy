/**
 * Cập nhật image tag / chartVersion của một app trong repo GitOps (envs/<env>/<app>.yaml) — xem resources/cicd/update-gitops.sh.
 *   gitopsUpdate(app: 'demo-backend', env: 'staging',    mode: 'push', tag: '1.4.0-rc.1')
 *   gitopsUpdate(app: 'demo-backend', env: 'production', mode: 'mr',   tag: '1.4.0')   // nhánh promote/production-demo-backend + MR (bản mới đè MR đang mở)
 *   gitopsUpdate(kind: 'chart', app: 'demo-backend', env: 'dev', mode: 'push', tag: '0.8.0')   // chartVersion
 * repo / credentialsId mặc định lấy từ cicdConfig() (gitopsRepo / gitopsCredentialsId).
 */
def call(Map cfg) {
    def c = cicdConfig()
    writeFile file: "${env.WORKSPACE}@tmp/update-gitops.sh", text: libraryResource('cicd/update-gitops.sh')
    withCredentials([sshUserPrivateKey(credentialsId: cfg.credentialsId ?: c.gitopsCredentialsId, keyFileVariable: 'GITOPS_KEY')]) {
        withEnv(["TAG=${cfg.tag}", "GITOPS_REPO=${cfg.repo ?: c.gitopsRepo}", "APP_NAME=${cfg.app}", "KIND=${cfg.kind ?: 'image'}",
                 "ENV_NAME=${cfg.env}", "MODE=${cfg.mode ?: 'push'}"]) {
            sh 'bash "$WORKSPACE@tmp/update-gitops.sh" "$ENV_NAME" "$MODE"'
        }
    }
}
