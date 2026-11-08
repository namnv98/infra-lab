/**
 * Cập nhật tag image của một môi trường trong repo GitOps (envs/<env>/values.yaml).
 *   gitopsUpdate(env: 'staging',    mode: 'push', repo: 'git@gitlab.com:g/demo-gitops.git', tag: 'abc123')   // commit thẳng main
 *   gitopsUpdate(env: 'production', mode: 'mr',   repo: ..., tag: ...)                                       // nhánh promote + Merge Request
 * credentialsId: SSH key có quyền ghi repo GitOps (mặc định 'gitlab-gitops-ssh').
 */
def call(Map cfg) {
  def script = "${env.WORKSPACE}@tmp/update-gitops.sh"
  writeFile file: script, text: libraryResource('cicd/update-gitops.sh')
  withCredentials([sshUserPrivateKey(credentialsId: cfg.credentialsId ?: 'gitlab-gitops-ssh', keyFileVariable: 'GITOPS_KEY')]) {
    withEnv(["TAG=${cfg.tag}", "GITOPS_REPO=${cfg.repo}", "GITOPS_IMAGE=${cfg.image ?: ''}"]) {
      sh "bash '${script}' '${cfg.env}' '${cfg.mode ?: 'push'}'"
    }
  }
}
