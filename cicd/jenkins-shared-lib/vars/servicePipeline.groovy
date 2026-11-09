/**
 * Pipeline chuẩn cho service đóng gói bằng Dockerfile (Dockerfile có stage "test").
 *
 *   @Library('cicd-lib') _
 *   servicePipeline(name: 'demo-backend', mavenSettings: true)
 *
 * Build once: image chỉ build MỘT lần (ở main hoặc nhánh hotfix), các môi trường sau chỉ gắn thêm tên cho đúng image đó.
 *   nhánh khác            : test → build image (không push, không deploy)
 *   main                  : test → build → push image <commit> → GitOps dev (commit envs/dev)
 *   hotfix/* , release/*  : test → build → push image <commit> (KHÔNG deploy dev) → đánh tag rc / release trên nhánh này
 *   tag vX.Y.Z-rc.N       : gắn tên X.Y.Z-rc.N cho image <commit> → GitOps staging (commit envs/staging)
 *   tag vX.Y.Z            : commit phải có tag vX.Y.Z-rc.N (đã qua staging) → gắn tên X.Y.Z → MR production (envs/production)
 *   tag khác              : chỉ test + build
 * Tag rc / release trên commit chưa có image → build lỗi (không tự build lại).
 * Test / build chỉ dùng credential Nexus CHỈ ĐỌC; credential ghi chỉ dùng khi push image.
 *
 * Tham số: name (bắt buộc); mavenSettings false (docker build nhận settings.xml Nexus qua BuildKit secret);
 * timeoutMinutes 30; còn lại mặc định ở cicdConfig().
 */
def call(Map cfg) {
    assert cfg.name: 'servicePipeline cần name'
    def c = cicdConfig() + [mavenSettings: false, timeoutMinutes: 30] + cfg
    def image = "${c.registry}/${c.name}"
    def tagName = env.TAG_NAME ?: ''
    def branch = env.BRANCH_NAME ?: ''
    def kind = tagName ==~ /^v\d+\.\d+\.\d+-rc\.\d+$/ ? 'rc'
             : tagName ==~ /^v\d+\.\d+\.\d+$/          ? 'release'
             : tagName                                ? 'other-tag'
             : branch == c.releaseBranch              ? 'main'
             : branch ==~ c.hotfixBranches            ? 'hotfix'
             :                                          'branch'
    def promote = kind in ['rc', 'release']        // chỉ gắn tên cho image có sẵn, không build
    def publish = kind in ['main', 'hotfix']       // build xong thì push image <commit>

    def build = { Map b ->
        if (c.mavenSettings) {
            withMavenSettings(credentialsId: c.readCredentialsId) { s -> dockerBuild(b + [secrets: [maven_settings: s]]) }
        } else {
            dockerBuild(b)
        }
    }
    def gitops = { String envName, String mode -> gitopsUpdate(app: c.name, env: envName, mode: mode, tag: env.TAG, repo: c.gitopsRepo, credentialsId: c.gitopsCredentialsId) }

    pipeline {
        agent any
        options {
            disableConcurrentBuilds()
            timeout(time: c.timeoutMinutes, unit: 'MINUTES')
            buildDiscarder(logRotator(numToKeepStr: '20'))
        }
        stages {
            stage('Resolve version') {
                steps {
                    script {
                        env.SHA = sh(script: 'git rev-parse --short=8 HEAD', returnStdout: true).trim()
                        env.TAG = promote ? tagName.substring(1) : env.SHA
                        echo "${c.name}: ${kind} — ${tagName ?: branch} — commit ${env.SHA} — image tag ${env.TAG}"
                        if (kind == 'other-tag') echo "Tag ${tagName} không theo dạng vX.Y.Z hoặc vX.Y.Z-rc.N — chỉ test + build"
                    }
                }
            }
            stage('Verify release candidate') {
                when { expression { kind == 'release' } }
                steps {
                    script {
                        def prefix = "${tagName}-rc."
                        def rcs = commitTags("${prefix}*", c.gitCredentialsId).findAll { it.startsWith(prefix) && it.substring(prefix.length()) ==~ /\d+/ }
                        if (!rcs) error("Commit ${env.SHA} chưa có tag ${tagName}-rc.N — bản phát hành phải là commit đã lên staging. Đánh tag rc trước.")
                        echo "Commit ${env.SHA} đã lên staging với: ${rcs.join(', ')}"
                    }
                }
            }
            stage('Retag image') {
                when { expression { promote } }
                steps { script { dockerRetag(image: image, from: env.SHA, to: env.TAG, credentialsId: c.registryCredentialsId) } }
            }
            stage('Test') {
                when { expression { !promote } }
                steps { script { build(image: "${c.name}-test", tag: env.TAG, target: 'test', pull: true) } }
            }
            stage('Build image') {
                when { expression { !promote } }
                steps { script { build(image: image, tag: env.TAG, buildArgs: [VERSION: env.TAG]) } }
            }
            stage('Push image') {
                when { expression { publish } }
                steps { script { dockerPush(image: image, tag: env.TAG, credentialsId: c.registryCredentialsId) } }
            }
            stage('GitOps: dev') {
                when { expression { kind == 'main' && c.devEnv } }
                steps { script { gitops(c.devEnv, 'push') } }
            }
            stage('GitOps: staging') {
                when { expression { kind == 'rc' && c.stagingEnv } }
                steps { script { gitops(c.stagingEnv, 'push') } }
            }
            stage('GitOps: production (MR)') {
                when { expression { kind == 'release' && c.productionEnv } }
                steps { script { gitops(c.productionEnv, 'mr') } }
            }
        }
        post {
            always {
                // image của build này + build cache BuildKit không dùng quá 7 ngày (để đĩa máy Jenkins không đầy dần)
                sh "docker image rm -f '${c.name}-test:${env.TAG}' '${image}:${env.TAG}' >/dev/null 2>&1 || true"
                sh 'docker builder prune -f --filter until=168h >/dev/null 2>&1 || true'
            }
        }
    }
}

/** Các tag trên remote (khớp pattern của git ls-remote) trỏ vào commit HEAD hiện tại. */
private List commitTags(String pattern, String credentialsId) {
    def out = ''
    withCredentials([sshUserPrivateKey(credentialsId: credentialsId, keyFileVariable: 'GIT_KEY')]) {
        withEnv(["PATTERN=${pattern}"]) {
            out = sh(returnStdout: true, script: '''
                export GIT_SSH_COMMAND="ssh -i $GIT_KEY -o IdentitiesOnly=yes -o BatchMode=yes"
                HEAD_SHA=$(git rev-parse HEAD)
                # tag annotated có thêm dòng "<commit> refs/tags/x^{}" → so cả hai dạng
                git ls-remote --tags origin "$PATTERN" | awk -v h="$HEAD_SHA" '$1 == h { sub("refs/tags/", "", $2); sub(/\\^\\{\\}$/, "", $2); print $2 }' | sort -u
            ''').trim()
        }
    }
    return out ? out.split('\n') as List : []
}
