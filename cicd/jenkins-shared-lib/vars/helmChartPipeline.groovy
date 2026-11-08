/**
 * Pipeline cho repo chỉ chứa Helm chart (mỗi thư mục con có Chart.yaml là một chart).
 *   @Library('cicd-lib') _
 *   helmChartPipeline()
 * Mọi nhánh: lint · releaseBranch: package + push Nexus (xem vars/helmPublish.groovy)
 * Service có chart riêng thì không cần pipeline này — servicePipeline tự xử lý thư mục chart/.
 */
def call(Map cfg = [:]) {
  def c = [releaseBranch: cicdConfig().releaseBranch] + cfg
  pipeline {
    agent any
    options { disableConcurrentBuilds(); buildDiscarder(logRotator(numToKeepStr: '20')) }
    stages {
      stage('Lint / publish charts') {
        steps {
          script {
            def charts = sh(script: 'for d in */; do [ -f "$d/Chart.yaml" ] && echo "${d%/}"; done', returnStdout: true).trim().split('\n') as List
            echo "Charts: ${charts}"
            helmPublish(charts: charts, push: env.BRANCH_NAME == c.releaseBranch)
          }
        }
      }
    }
  }
}
