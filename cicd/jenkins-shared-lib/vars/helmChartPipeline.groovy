/**
 * Pipeline cho repo Helm chart tập trung (mỗi thư mục con có Chart.yaml là một chart; library chart dùng chung được).
 *   @Library('cicd-lib') _
 *   helmChartPipeline()
 * Mọi nhánh     : dependency update + lint (+ template nếu không phải library)
 * releaseBranch : package + push Nexus (chỉ version mới) → với mỗi chart **ứng dụng** vừa phát hành:
 *                 dev: sửa chartVersion trong demo-gitops/envs/dev/<chart>.yaml (push thẳng)
 *                 staging và production: MR promote/<env>-<chart>-chart (bản mới đè MR đang mở)
 * Chart chưa có file envs/<env>/<chart>.yaml → bỏ qua môi trường đó.
 */
def call(Map cfg = [:]) {
    def c = cicdConfig() + cfg
    pipeline {
        agent any
        options {
            disableConcurrentBuilds()
            timeout(time: 20, unit: 'MINUTES')
            buildDiscarder(logRotator(numToKeepStr: '20'))
        }
        stages {
            stage('Lint & publish charts') {
                steps {
                    script {
                        sh 'git clean -ffdx'
                        // bỏ charts/, Chart.lock, .tgz còn sót từ build trước (vd. dependency đã gỡ)
                        def charts = sh(script: 'for d in */; do [ -f "$d/Chart.yaml" ] && echo "${d%/}"; done; true', returnStdout: true).trim().split('\n').findAll { it } as List
                        if (!charts) error('Không tìm thấy chart nào (thư mục con có Chart.yaml) trong repo')
                        echo "Charts: ${charts}"
                        env.PUBLISHED = helmPublish(charts: charts, push: env.BRANCH_NAME == c.releaseBranch).collect { "${it.name}:${it.version}" }.join(' ')
                        echo "Chart ứng dụng phát hành mới: ${env.PUBLISHED ?: '(không có)'}"
                    }
                }
            }
            stage('GitOps: dev') {
                when { expression { env.BRANCH_NAME == c.releaseBranch && env.PUBLISHED && c.devEnv } }
                steps {
                    script {
                        env.PUBLISHED.split(' ').each { p ->
                            def (n, v) = p.tokenize(':')
                            gitopsUpdate(kind: 'chart', app: n, env: c.devEnv, mode: 'push', tag: v, repo: c.gitopsRepo, credentialsId: c.gitopsCredentialsId)
                        }
                    }
                }
            }
            stage('GitOps: staging + production (MR)') {
                when { expression { env.BRANCH_NAME == c.releaseBranch && env.PUBLISHED } }
                steps {
                    script {
                        env.PUBLISHED.split(' ').each { p ->
                            def (n, v) = p.tokenize(':')
                            [c.stagingEnv, c.productionEnv].findAll { it }.each { e ->
                                gitopsUpdate(kind: 'chart', app: n, env: e, mode: 'mr', repo: c.gitopsRepo, tag: v, credentialsId: c.gitopsCredentialsId)
                            }
                        }
                    }
                }
            }
        }
    }
}
