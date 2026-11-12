/**
 * Pipeline chuẩn cho service đóng gói bằng Dockerfile (Dockerfile có stage "test").
 *
 *   @Library('cicd-lib') _
 *   servicePipeline(name: 'demo-backend', mavenSettings: true)
 *
 * Build once: image <commit> build MỘT lần, các môi trường sau chỉ gắn thêm tên cho đúng image đó.
 *   nhánh khác            : test → build image (không push, không deploy)
 *   dev                   : test → build → push image <commit> → GitOps dev (push envs/dev)
 *   main                  : nhận code từ dev. Image <commit> đã có (merge fast-forward) → dùng lại, không build;
 *                           chưa có (merge commit) → test → build → push. KHÔNG deploy.
 *   hotfix/* , release/*  : như main (build + push image <commit>, không deploy)
 *   tag vX.Y.Z            : commit phải nằm trên main (hoặc hotfix/*, release/*) → gắn tên X.Y.Z cho image <commit>
 *                           → GitOps staging (push envs/staging) + MR production (envs/production)
 *                           UAT ổn mới merge MR production; UAT lỗi → sửa ở dev, merge main, tag version mới (MR prod bị đè)
 *   tag khác              : chỉ test + build
 * Tag trên commit chưa có image → build lỗi (không tự build lại).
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
    def kind = tagName ==~ /^v\d+\.\d+\.\d+$/ ? 'release'
             : tagName                      ? 'other-tag'
             : branch == c.devBranch        ? 'dev'
             : branch == c.releaseBranch    ? 'main'
             : branch ==~ c.hotfixBranches  ? 'hotfix'
             :                                'branch'
    def promote = kind == 'release'                    // chỉ gắn tên cho image có sẵn, không build
    def publish = kind in ['dev', 'main', 'hotfix']    // build xong thì push image <commit>
    def reuse = { env.REUSE == 'true' }                // main: image <commit> đã build ở dev → bỏ qua build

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
                        if (kind == 'other-tag') echo "Tag ${tagName} không theo dạng vX.Y.Z — chỉ test + build"
                        if (kind in ['main', 'hotfix']) {
                            env.REUSE = dockerImageExists(image: image, tag: env.SHA) ? 'true' : 'false'
                            if (reuse()) echo "Image ${image}:${env.SHA} đã build ở nhánh ${c.devBranch} — dùng lại, không build"
                        }
                    }
                }
            }
            stage('Verify tag on main') {
                when { expression { promote } }
                steps {
                    script {
                        def on = branchesContainingHead(c.gitCredentialsId)
                        def ok = on.findAll { it == c.releaseBranch || it ==~ c.hotfixBranches }
                        if (!ok) error("Commit ${env.SHA} không nằm trên ${c.releaseBranch} (hay hotfix/*, release/*)${on ? ' — chỉ có ở: ' + on.join(', ') : ''}. Merge ${c.devBranch} → ${c.releaseBranch} rồi đánh tag trên ${c.releaseBranch}.")
                        echo "Commit ${env.SHA} nằm trên: ${ok.join(', ')}"
                    }
                }
            }
            stage('Retag image') {
                when { expression { promote } }
                steps { script { dockerRetag(image: image, from: env.SHA, to: env.TAG, credentialsId: c.registryCredentialsId) } }
            }
            stage('Test') {
                when { expression { !promote && !reuse() } }
                steps { script { build(image: "${c.name}-test", tag: env.TAG, target: 'test', pull: true) } }
            }
            stage('Build image') {
                when { expression { !promote && !reuse() } }
                steps { script { build(image: image, tag: env.TAG, buildArgs: [VERSION: env.TAG]) } }
            }
            stage('Push image') {
                when { expression { publish && !reuse() } }
                steps { script { dockerPush(image: image, tag: env.TAG, credentialsId: c.registryCredentialsId) } }
            }
            stage('GitOps: dev') {
                when { expression { kind == 'dev' && c.devEnv } }
                steps { script { gitops(c.devEnv, 'push') } }
            }
            stage('GitOps: staging') {
                when { expression { kind == 'release' && c.stagingEnv } }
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

/** Các nhánh trên remote chứa commit HEAD (để kiểm tra tag đánh trên main / hotfix). */
private List branchesContainingHead(String credentialsId) {
    def out = ''
    withCredentials([sshUserPrivateKey(credentialsId: credentialsId, keyFileVariable: 'GIT_KEY')]) {
        out = sh(returnStdout: true, script: '''
            export GIT_SSH_COMMAND="ssh -i $GIT_KEY -o IdentitiesOnly=yes -o BatchMode=yes"
            git fetch -q --no-tags origin '+refs/heads/*:refs/remotes/cicd-check/*'
            git for-each-ref --contains HEAD --format='%(refname)' refs/remotes/cicd-check/ | sed 's#^refs/remotes/cicd-check/##'
        ''').trim()
    }
    return out ? out.split('\n') as List : []
}
