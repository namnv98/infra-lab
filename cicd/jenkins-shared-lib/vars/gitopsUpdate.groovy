/**
 * Cập nhật tag image của một app trong repo GitOps (envs/<env>/<app>.yaml).
 *   gitopsUpdate(app: 'demo-backend', env: 'staging',    mode: 'push', repo: 'git@gitlab.com:g/demo-gitops.git', tag: 'abc123')
 *   gitopsUpdate(app: 'demo-backend', env: 'production', mode: 'mr',   repo: ..., tag: ...)   // nhánh promote + Merge Request
 *   gitopsUpdate(kind: 'chart', app: 'demo-backend', env: 'staging', mode: 'push', repo: ..., tag: '0.2.0')     // version chart (argocd/<app>-<env>.yaml)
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
