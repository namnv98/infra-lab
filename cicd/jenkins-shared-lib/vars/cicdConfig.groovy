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
    releaseBranch:         'main',          // main → build image <commit> → deploy dev
    devEnv:                'dev',
    stagingEnv:            'staging',       // UAT: tag vX.Y.Z-rc.N → image X.Y.Z-rc.N (dùng lại image của commit)
    productionEnv:         'production',    // MR mở từ tag rc; merge = deploy đúng image đã qua UAT
  ]
}
