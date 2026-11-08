/**
 * Pipeline chuẩn cho service đóng gói bằng Dockerfile. Dockerfile phải có stage "test" chạy test
 * (go test / mvn verify / npm test…) — Jenkins không cần cài Go, JDK hay Node.
 *
 *   @Library('cicd-lib') _
 *   servicePipeline(name: 'demo-backend', gitopsRepo: 'git@gitlab.com:namnv-group1/demo-gitops.git', mavenSettings: true)
 *
 * Mọi nhánh / MR : test → build image
 * releaseBranch  : + push registry → cập nhật staging (commit) → mở MR promote production
 *
 * Tham số (mặc định):
 *   name                  (bắt buộc) tên service = tên image = file envs/<env>/<name>.yaml
 *   gitopsRepo            (bắt buộc) repo GitOps
 *   mavenSettings         false   true: docker build nhận settings.xml Nexus qua secret "maven_settings"
 *   registry              '10.50.16.3:8082'
 *   registryCredentialsId 'nexus-ci'
 *   gitopsCredentialsId   'gitlab-gitops-ssh'
 *   releaseBranch         'main'
 *   stagingEnv            'staging'      (rỗng = bỏ qua)
 *   productionEnv         'production'   (rỗng = bỏ qua)
 */
def call(Map cfg) {
  assert cfg.name && cfg.gitopsRepo : 'servicePipeline cần name và gitopsRepo'
  def c = [registry: '10.50.16.3:8082', registryCredentialsId: 'nexus-ci', gitopsCredentialsId: 'gitlab-gitops-ssh',
           releaseBranch: 'main', stagingEnv: 'staging', productionEnv: 'production', mavenSettings: false] + cfg
  def image = "${c.registry}/${c.name}"
  def isRelease = { env.BRANCH_NAME == c.releaseBranch }
  // docker build (test + image), kèm settings.xml Nexus nếu cần
  def build = { Map b ->
    if (c.mavenSettings) {
      withMavenSettings(credentialsId: c.registryCredentialsId) { s -> dockerBuild(b + [secrets: [maven_settings: s]]) }
    } else {
      dockerBuild(b)
    }
  }

  pipeline {
    agent any
    options {
      disableConcurrentBuilds()
      buildDiscarder(logRotator(numToKeepStr: '20'))
    }
    stages {
      stage('Version') {
        steps {
          script { env.TAG = sh(script: 'git rev-parse --short=8 HEAD', returnStdout: true).trim() }
          echo "${c.name}: branch ${env.BRANCH_NAME}, tag ${env.TAG}"
        }
      }
      stage('Test') {
        steps { script { build(image: "${c.name}-test", tag: env.TAG, target: 'test', pull: true) } }
      }
      stage('Build image') {
        steps { script { build(image: image, tag: env.TAG, buildArgs: [VERSION: env.TAG]) } }
      }
      stage('Push image') {
        when { expression { isRelease() } }
        steps { script { dockerPush(image: image, tag: env.TAG, credentialsId: c.registryCredentialsId) } }
      }
      stage('Deploy staging') {
        when { expression { isRelease() && c.stagingEnv } }
        steps { script { gitopsUpdate(app: c.name, env: c.stagingEnv, mode: 'push', repo: c.gitopsRepo, tag: env.TAG, credentialsId: c.gitopsCredentialsId) } }
      }
      stage('Promote production (MR)') {
        when { expression { isRelease() && c.productionEnv } }
        steps { script { gitopsUpdate(app: c.name, env: c.productionEnv, mode: 'mr', repo: c.gitopsRepo, tag: env.TAG, credentialsId: c.gitopsCredentialsId) } }
      }
    }
    post {
      always {
        sh "docker image rm -f ${c.name}-test:${env.TAG} ${image}:${env.TAG} >/dev/null 2>&1 || true"
      }
    }
  }
}
