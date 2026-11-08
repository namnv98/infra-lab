/**
 * Pipeline cho repo Helm chart: mỗi thư mục con có Chart.yaml là một chart.
 *
 *   @Library('cicd-lib') _
 *   helmChartPipeline()
 *
 * Mọi nhánh / MR : helm lint + helm template
 * releaseBranch  : helm package → push Nexus helm-hosted (bỏ qua chart có version đã tồn tại trên Nexus)
 * Helm chạy trong container (helmImage) — Jenkins không cần cài helm.
 *
 * Tham số: helmImage 'alpine/helm:3.19.0', helmRepo '<nexusUrl>/repository/helm-hosted'; credential / nhánh từ cicdConfig()
 */
def call(Map cfg = [:]) {
  def d = cicdConfig()
  def c = [helmImage: 'alpine/helm:3.19.0', helmRepo: "${d.nexusUrl}/repository/helm-hosted",
           credentialsId: d.registryCredentialsId, releaseBranch: d.releaseBranch] + cfg
  def helm = { String args -> sh "docker run --rm -u \$(id -u):\$(id -g) -e HOME=/tmp -v \"\$PWD\":/w -w /w ${c.helmImage} ${args}" }

  pipeline {
    agent any
    options {
      disableConcurrentBuilds()
      buildDiscarder(logRotator(numToKeepStr: '20'))
    }
    stages {
      stage('Lint') {
        steps {
          script {
            env.CHARTS = sh(script: "ls -d */ | tr -d / | while read d; do [ -f \"\$d/Chart.yaml\" ] && echo \$d; done | tr '\\n' ' '", returnStdout: true).trim()
            echo "Charts: ${env.CHARTS}"
            env.CHARTS.split(' ').each { ch -> helm("lint ${ch}"); helm("template t ${ch} >/dev/null") }
          }
        }
      }
      stage('Package & push') {
        when { expression { env.BRANCH_NAME == c.releaseBranch } }
        steps {
          script {
            sh 'rm -rf .packages && mkdir -p .packages'
            env.CHARTS.split(' ').each { ch -> helm("package ${ch} -d .packages") }
            withCredentials([usernamePassword(credentialsId: c.credentialsId, usernameVariable: 'NEXUS_USER', passwordVariable: 'NEXUS_PASS')]) {
              withEnv(["HELM_REPO=${c.helmRepo}"]) {
                sh '''#!/bin/bash
                  set -eu
                  for f in .packages/*.tgz; do
                    name=$(basename "$f")
                    code=$(curl -s -o /dev/null -w '%{http_code}' -u "$NEXUS_USER:$NEXUS_PASS" "$HELM_REPO/$name")
                    if [ "$code" = 200 ]; then
                      # Đã có version này: nếu nội dung khác → quên tăng version
                      curl -s -u "$NEXUS_USER:$NEXUS_PASS" -o /tmp/remote.tgz "$HELM_REPO/$name"
                      if tar -xzOf /tmp/remote.tgz | cmp -s - <(tar -xzOf "$f"); then echo "$name: đã có trên Nexus, giống hệt — bỏ qua"
                      else echo "$name: version đã tồn tại nhưng nội dung khác — hãy tăng version trong Chart.yaml"; exit 1; fi
                    else
                      curl -sf -u "$NEXUS_USER:$NEXUS_PASS" --upload-file "$f" "$HELM_REPO/$name" && echo "$name: đã đẩy lên Nexus"
                    fi
                  done
                '''
              }
            }
          }
        }
      }
    }
  }
}
