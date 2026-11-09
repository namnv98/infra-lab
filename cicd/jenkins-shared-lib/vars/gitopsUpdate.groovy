/**
 * Cập nhật image tag / chartVersion của một app trong repo GitOps (envs/<env>/<app>.yaml) — xem resources/cicd/update-gitops.sh.
 *   gitopsUpdate(app: 'demo-backend', env: 'staging',    mode: 'push', repo: 'git@gitlab.com:g/demo-gitops.git', tag: 'abc123')
 *   gitopsUpdate(app: 'demo-backend', env: 'production', mode: 'mr',   repo: ..., tag: ...)   // nhánh promote/production-demo-backend + MR (bản mới đè MR đang mở)
 *   gitopsUpdate(kind: 'chart', app: 'demo-backend', env: 'staging', mode: 'push', repo: ..., tag: '0.2.0')     // chartVersion trong envs/<env>/<app>.yaml
 * credentialsId: SSH key có quyền ghi repo GitOps (mặc định 'gitlab-gitops-ssh').
 */
def call(Map cfg) {
    def script = "${env.WORKSPACE}@tmp/update-gitops.sh"
    writeFile file: script, text: libraryResource('cicd/update-gitops.sh')
    withCredentials([sshUserPrivateKey(credentialsId: cfg.credentialsId ?: 'gitlab-gitops-ssh', keyFileVariable: 'GITOPS_KEY')]) {
        withEnv(["TAG=${cfg.tag}", "GITOPS_REPO=${cfg.repo}", "APP_NAME=${cfg.app}", "KIND=${cfg.kind ?: 'image'}"]) {
            sh "bash '${script}' '${cfg.env}' '${cfg.mode ?: 'push'}'"
        }
    }
}
