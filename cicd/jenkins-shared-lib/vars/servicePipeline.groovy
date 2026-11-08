/**
 * Pipeline chuẩn cho service đóng gói bằng Dockerfile (Dockerfile có stage "test").
 *
 *   @Library('cicd-lib') _
 *   servicePipeline(name: 'demo-backend', mavenSettings: true)
 *
 * Theo sự kiện:
 *   nhánh / MR           : test → build image (không push, không deploy)
 *   main                 : test → build → push image <commit> → deploy DEV (commit envs/dev)
 *   tag vX.Y.Z-rc.N      : gắn tag X.Y.Z-rc.N cho image <commit> đã build ở main (không build lại; chưa có thì build)
 *                          → deploy UAT (commit envs/staging) → mở MR promote PRODUCTION
 *   tag vX.Y.Z           : gắn tag X.Y.Z cho image <commit> (đánh dấu bản phát hành), không deploy
 *
 * Tham số: name (bắt buộc); mavenSettings false (docker build nhận settings.xml Nexus);
 * còn lại (registry, gitopsRepo, credential, releaseBranch, devEnv/stagingEnv/productionEnv) mặc định ở cicdConfig().
 */
def call(Map cfg) {
  assert cfg.name : 'servicePipeline cần name'
  def c = cicdConfig() + [mavenSettings: false] + cfg
  def image = "${c.registry}/${c.name}"
  def tagName = env.TAG_NAME ?: ''
  def kind = tagName ==~ /^v\d+\.\d+\.\d+-rc\.\d+$/ ? 'rc'
           : tagName ==~ /^v\d+\.\d+\.\d+$/          ? 'release'
           : env.BRANCH_NAME == c.releaseBranch     ? 'main'
           : tagName                                ? 'other-tag'
           :                                          'branch'
  def build = { Map b ->
    if (c.mavenSettings) {
      withMavenSettings(credentialsId: c.registryCredentialsId, nexusUrl: c.nexusUrl) { s -> dockerBuild(b + [secrets: [maven_settings: s]]) }
    } else {
      dockerBuild(b)
    }
  }
  def gitops = { String envName, String mode -> gitopsUpdate(app: c.name, env: envName, mode: mode, repo: c.gitopsRepo, tag: env.TAG, credentialsId: c.gitopsCredentialsId) }

  pipeline {
    agent any
    options {
      disableConcurrentBuilds()
      buildDiscarder(logRotator(numToKeepStr: '20'))
    }
    stages {
      stage('Version') {
        steps {
          script {
            env.SHA = sh(script: 'git rev-parse --short=8 HEAD', returnStdout: true).trim()
            env.TAG = (kind in ['rc', 'release']) ? tagName.substring(1) : env.SHA
            env.REUSED = 'false'
            echo "${c.name}: ${kind} — ${tagName ?: env.BRANCH_NAME} — commit ${env.SHA} — image tag ${env.TAG}"
            if (kind == 'other-tag') echo "Tag ${tagName} không theo dạng vX.Y.Z hoặc vX.Y.Z-rc.N — chỉ test + build"
          }
        }
      }
      stage('Reuse image (build once)') {
        when { expression { kind in ['rc', 'release'] } }
        steps { script { env.REUSED = dockerRetag(image: image, from: env.SHA, to: env.TAG, credentialsId: c.registryCredentialsId).toString() } }
      }
      stage('Test') {
        when { expression { env.REUSED != 'true' } }
        steps { script { build(image: "${c.name}-test", tag: env.TAG, target: 'test', pull: true) } }
      }
      stage('Build image') {
        when { expression { env.REUSED != 'true' } }
        steps { script { build(image: image, tag: env.TAG, buildArgs: [VERSION: env.TAG]) } }
      }
      stage('Push image') {
        when { expression { env.REUSED != 'true' && kind in ['main', 'rc', 'release'] } }
        steps { script { dockerPush(image: image, tag: env.TAG, credentialsId: c.registryCredentialsId) } }
      }
      stage('Deploy DEV') {
        when { expression { kind == 'main' && c.devEnv } }
        steps { script { gitops(c.devEnv, 'push') } }
      }
      stage('Deploy UAT') {
        when { expression { kind == 'rc' && c.stagingEnv } }
        steps { script { gitops(c.stagingEnv, 'push') } }
      }
      stage('Promote PRODUCTION (MR)') {
        when { expression { kind == 'rc' && c.productionEnv } }
        steps { script { gitops(c.productionEnv, 'mr') } }
      }
    }
    post {
      always {
        sh "docker image rm -f ${c.name}-test:${env.TAG} ${image}:${env.TAG} >/dev/null 2>&1 || true"
      }
    }
  }
}
