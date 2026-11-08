/**
 * helm lint / package / push chart lên Nexus helm-hosted. Helm chạy trong container — Jenkins không cần cài helm.
 *   helmPublish(charts: ['chart'], push: true)    // charts: danh sách thư mục chứa Chart.yaml
 * Version đã có trên Nexus: nội dung giống hệt → bỏ qua; khác → lỗi (quên tăng version trong Chart.yaml).
 * push: false → chỉ lint + template (nhánh / MR).
 */
def call(Map cfg) {
  def d = cicdConfig()
  def c = [helmImage: 'alpine/helm:3.19.0', helmRepo: "${d.nexusUrl}/repository/helm-hosted",
           credentialsId: d.registryCredentialsId, push: false] + cfg
  def helm = { String args -> sh "docker run --rm -u \$(id -u):\$(id -g) -e HOME=/tmp -v \"\$PWD\":/w -w /w ${c.helmImage} ${args}" }

  c.charts.each { ch -> helm("lint ${ch}"); helm("template t ${ch} >/dev/null") }
  if (!c.push) return

  sh 'rm -rf .helm-packages && mkdir -p .helm-packages'
  c.charts.each { ch -> helm("package ${ch} -d .helm-packages") }
  withCredentials([usernamePassword(credentialsId: c.credentialsId, usernameVariable: 'NEXUS_USER', passwordVariable: 'NEXUS_PASS')]) {
    withEnv(["HELM_REPO=${c.helmRepo}"]) {
      sh '''#!/bin/bash
        set -eu
        for f in .helm-packages/*.tgz; do
          name=$(basename "$f")
          code=$(curl -s -o /dev/null -w '%{http_code}' -u "$NEXUS_USER:$NEXUS_PASS" "$HELM_REPO/$name")
          if [ "$code" = 200 ]; then
            curl -s -u "$NEXUS_USER:$NEXUS_PASS" -o /tmp/remote-chart.tgz "$HELM_REPO/$name"
            if cmp -s <(tar -xzOf /tmp/remote-chart.tgz) <(tar -xzOf "$f"); then echo "$name: đã có trên Nexus, giống hệt — bỏ qua"
            else echo "$name: version đã tồn tại nhưng nội dung khác — hãy tăng version trong Chart.yaml"; exit 1; fi
          else
            curl -sf -u "$NEXUS_USER:$NEXUS_PASS" --upload-file "$f" "$HELM_REPO/$name" && echo "$name: đã đẩy lên Nexus"
          fi
        done
        rm -rf .helm-packages
      '''
    }
  }
}
