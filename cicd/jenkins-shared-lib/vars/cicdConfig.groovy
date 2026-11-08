/**
 * Cấu hình mặc định dùng chung cho mọi pipeline trong cicd-lib — sửa ở đây, áp dụng cho mọi repo.
 * Jenkinsfile chỉ cần truyền tham số khác mặc định:  servicePipeline(name: 'x', gitopsRepo: '...')
 */
def call() {
  [
    registry:              '10.50.16.3:8082',                              // Nexus docker-hosted
    nexusUrl:              'http://10.50.16.3:8081',                       // Nexus (maven)
    registryCredentialsId: 'nexus-ci',                                     // user/pass Nexus (docker + maven)
    gitopsRepo:            'git@gitlab.com:namnv-group1/demo-gitops.git',  // repo GitOps
    gitopsCredentialsId:   'gitlab-gitops-ssh',                            // SSH key ghi repo GitOps
    releaseBranch:         'main',
    stagingEnv:            'staging',
    productionEnv:         'production',
  ]
}
