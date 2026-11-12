/**
 * helm lint / package / push chart lên Nexus helm-hosted. Helm chạy trong container (image kéo qua Nexus, withToolRegistry) — Jenkins không cần cài helm.
 *   def published = helmPublish(charts: ['demo-backend', 'web-lib'], push: true)   // → [[name:'demo-backend', version:'0.2.0'], …]
 * - Chart có dependencies (vd. library chart qua file://) → helm dependency update trước (library được nhúng vào .tgz).
 * - Library chart (type: library): chỉ lint, không render.
 * - Version đã có trên Nexus: nội dung giống hệt → bỏ qua; khác → lỗi (quên tăng version trong Chart.yaml).
 * Trả về danh sách chart **ứng dụng** vừa được đẩy mới (dùng để cập nhật repo GitOps).
 */
def call(Map cfg) {
    def published = []
    withToolRegistry { published = publish(cfg) }
    return published
}

private List publish(Map cfg) {
    def d = cicdConfig()
    def c = [helmImage: d.helmImage, helmRepo: "${d.nexusUrl}/repository/helm-hosted", credentialsId: d.registryCredentialsId, push: false] + cfg
    def helm = { String args -> sh "docker run --rm -u \$(id -u):\$(id -g) -e HOME=/tmp -v \"\$PWD\":/w -w /w ${c.helmImage} ${args}" }
    def isLibrary = { String ch -> readFile("${ch}/Chart.yaml") =~ /(?m)^type:\s*library\s*$/ }

    c.charts.each { ch ->
        if (readFile("${ch}/Chart.yaml").contains('dependencies:')) helm("dependency update ${ch}")
        helm("lint ${ch}")
        if (!isLibrary(ch)) helm("template t ${ch} >/dev/null")
    }
    if (!c.push) return []

    sh 'rm -rf .helm-packages && mkdir -p .helm-packages && rm -f .helm-published'
    c.charts.each { ch -> helm("package ${ch} -d .helm-packages") }
    withCredentials([usernamePassword(credentialsId: c.credentialsId, usernameVariable: 'NEXUS_USER', passwordVariable: 'NEXUS_PASS')]) {
        withEnv(["HELM_REPO=${c.helmRepo}", "CHARTS=${c.charts.join(' ')}"]) {
            sh '''#!/bin/bash
        set -eu
        touch .helm-published
        REMOTE=$(mktemp); trap 'rm -f "$REMOTE"' EXIT   # file tạm riêng, build song song không ghi đè nhau
        for d in $CHARTS; do
          n=$(awk '/^name:/{print $2; exit}' "$d/Chart.yaml"); v=$(awk '/^version:/{print $2; exit}' "$d/Chart.yaml")
          t=$(awk '/^type:/{print $2; exit}' "$d/Chart.yaml"); f=".helm-packages/$n-$v.tgz"; name=$(basename "$f")
          code=$(curl -s -o /dev/null -w '%{http_code}' -u "$NEXUS_USER:$NEXUS_PASS" "$HELM_REPO/$name")
          if [ "$code" = 200 ]; then
            curl -sf -u "$NEXUS_USER:$NEXUS_PASS" -o "$REMOTE" "$HELM_REPO/$name"
            if cmp -s <(tar -xzOf "$REMOTE") <(tar -xzOf "$f"); then echo "$name: đã có trên Nexus, giống hệt — bỏ qua"
            else echo "$name: version đã tồn tại nhưng nội dung khác — hãy tăng version trong $d/Chart.yaml"; exit 1; fi
          else
            curl -sf -u "$NEXUS_USER:$NEXUS_PASS" --upload-file "$f" "$HELM_REPO/$name" && echo "$name: đã đẩy lên Nexus"
            [ "$t" = library ] || echo "$n $v" >> .helm-published
          fi
        done
        rm -rf .helm-packages
      '''
        }
    }
    return readFile('.helm-published').trim().split('\n').findAll { it }.collect { l -> def p = l.split(' '); [name: p[0], version: p[1]] }
}
