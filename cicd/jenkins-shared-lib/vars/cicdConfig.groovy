/**
 * Cấu hình mặc định dùng chung cho mọi pipeline và step trong cicd-lib — sửa ở đây, áp dụng cho mọi repo.
 * Jenkinsfile chỉ cần truyền tham số khác mặc định:  servicePipeline(name: 'x', gitopsRepo: '...')
 */
def call() {
    [
        // Nexus
        registry             : '10.50.16.3:8082',                              // docker-hosted
        registryInsecure     : true,                                           // registry chạy HTTP (lab) → crane --insecure
        nexusUrl             : 'http://10.50.16.3:8081',                       // maven, helm
        registryCredentialsId: 'nexus-ci',                                     // GHI: docker push, maven deploy, helm push — chỉ dùng ở main / tag
        readCredentialsId    : 'nexus-read',                                   // CHỈ ĐỌC maven-public — dùng khi build / test (cả nhánh lạ)

        // GitLab
        gitCredentialsId     : 'gitlab-app-ssh',                               // SSH key đọc repo code (kiểm tra tag rc khi release)
        gitopsRepo           : 'git@gitlab.com:namnv-group1/demo-gitops.git',  // repo GitOps
        gitopsCredentialsId  : 'gitlab-gitops-ssh',                            // SSH key ghi repo GitOps
        gitopsNamespacePrefix: 'demo-',                                        // namespace = <prefix><env> (khớp ApplicationSet)

        // Nhánh và môi trường
        releaseBranch        : 'main',                          // main → image <commit> → dev
        hotfixBranches       : /^(hotfix|release)\/.+$/,        // build + push image <commit>, KHÔNG deploy dev; đánh tag rc / release từ đây
        devEnv               : 'dev',
        stagingEnv           : 'staging',                       // tag vX.Y.Z-rc.N → image X.Y.Z-rc.N (cùng image của commit)
        productionEnv        : 'production',                    // tag vX.Y.Z (commit đã có tag rc) → image X.Y.Z → MR; merge + Sync = deploy

        // Image công cụ (chạy trong container — máy Jenkins không cần cài)
        mavenImage           : 'maven:3.9-eclipse-temurin-21',
        helmImage            : 'alpine/helm:3.19.0',
        craneImage           : 'gcr.io/go-containerregistry/crane:v0.20.3',
        kubeconformImage     : 'ghcr.io/yannh/kubeconform:v0.6.7',
    ]
}
