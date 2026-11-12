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
        gitCredentialsId     : 'gitlab-app-ssh',                               // SSH key đọc repo code (kiểm tra tag nằm trên main)
        gitopsRepo           : 'git@gitlab.com:namnv-group1/demo-gitops.git',  // repo GitOps
        gitopsCredentialsId  : 'gitlab-gitops-ssh',                            // SSH key ghi repo GitOps
        gitopsNamespacePrefix: 'demo-',                                        // namespace = <prefix><env> (khớp ApplicationSet)

        // Nhánh và môi trường
        devBranch            : 'dev',                           // dev → image <commit> → môi trường dev
        releaseBranch        : 'main',                          // main: nhận code từ dev, không deploy; đánh tag vX.Y.Z ở đây (lib, chart: main vẫn là nhánh phát hành)
        hotfixBranches       : /^(hotfix|release)\/.+$/,        // build + push image <commit>, KHÔNG deploy dev; đánh tag release từ đây
        devEnv               : 'dev',
        stagingEnv           : 'staging',                       // tag vX.Y.Z → image X.Y.Z (cùng image của commit) → push thẳng
        productionEnv        : 'production',                    // cùng tag vX.Y.Z → MR; UAT ổn thì merge + Sync = deploy

        // Image công cụ (chạy trong container — máy Jenkins không cần cài). Kéo qua Nexus docker-group :8083
        // (proxy Docker Hub / gcr.io / ghcr.io + docker-hosted) — không phụ thuộc Internet, không dính giới hạn pull Docker Hub.
        // Docker trên máy Jenkins phải có 10.50.16.3:8083 trong insecure-registries và đã docker login (user chỉ đọc).
        toolRegistry         : '10.50.16.3:8083',
        mavenImage           : '10.50.16.3:8083/library/maven:3.9.9-eclipse-temurin-21',
        helmImage            : '10.50.16.3:8083/alpine/helm:3.19.0',
        craneImage           : '10.50.16.3:8083/go-containerregistry/crane:v0.20.3',
        kubeconformImage     : '10.50.16.3:8083/yannh/kubeconform:v0.6.7',
        alpineImage          : '10.50.16.3:8083/library/alpine:3.20',          // việc vặt: chown volume cache
    ]
}
