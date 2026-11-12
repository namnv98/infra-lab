/**
 * Pipeline cho thư viện Maven (jar) — không build image, không deploy lên cụm.
 *
 *   @Library('cicd-lib') _
 *   mavenLibPipeline(name: 'demo-lib')
 *
 *   nhánh khác   : mvn clean verify                              (credential Nexus CHỈ ĐỌC)
 *   main         : version trong pom là X.Y.Z-SNAPSHOT → mvn clean deploy → maven-snapshots
 *                  version không phải SNAPSHOT → chỉ verify (bản chính thức chỉ phát hành qua tag)
 *   tag vX.Y.Z   : đặt version = X.Y.Z (không sửa pom trên Git) → mvn clean deploy → maven-releases
 *                  (mỗi version chỉ phát hành được 1 lần — Nexus chặn ghi đè)
 * Maven chạy trong container (mavenImage, kéo qua Nexus — withToolRegistry); cache ~/.m2 dùng chung qua docker volume "jenkins-m2".
 *
 * Tham số: name (bắt buộc); còn lại mặc định ở cicdConfig() (mavenImage, nexusUrl, registryCredentialsId, readCredentialsId, releaseBranch).
 */
def call(Map cfg) {
    assert cfg.name: 'mavenLibPipeline cần name'
    def c = cicdConfig() + [timeoutMinutes: 30] + cfg
    def tagName = env.TAG_NAME ?: ''
    def kind = tagName ==~ /^v\d+\.\d+\.\d+$/          ? 'release'
             : tagName                                ? 'other-tag'
             : env.BRANCH_NAME == c.releaseBranch     ? 'main'
             :                                          'branch'
    def mvn = { String goals, String credentialsId ->
        withMavenSettings(credentialsId: credentialsId, nexusUrl: c.nexusUrl) { s ->
            withToolRegistry {
                withEnv(["MVN_IMAGE=${c.mavenImage}", "MVN_SETTINGS=${s}", "MVN_GOALS=${goals}"]) {
                    sh '''docker run --rm -u "$(id -u):$(id -g)" -e MAVEN_CONFIG=/m2 -e HOME=/tmp \
                            -v jenkins-m2:/m2 -v "$PWD":/src -v "$MVN_SETTINGS":/tmp/settings.xml:ro -w /src \
                            "$MVN_IMAGE" mvn -B -ntp -U -s /tmp/settings.xml -Dmaven.repo.local=/m2/repository $MVN_GOALS'''
                }
            }
        }
    }

    pipeline {
        agent any
        options {
            disableConcurrentBuilds()
            timeout(time: c.timeoutMinutes, unit: 'MINUTES')
            buildDiscarder(logRotator(numToKeepStr: '20'))
        }
        stages {
            stage('Prepare Maven cache') {
                steps {
                    // volume mới tạo thuộc root → chuyển cho user Jenkins; chỉ chown khi chưa đúng chủ (chown -R cả cache mỗi build rất chậm)
                    script {
                        withToolRegistry {
                            withEnv(["ALPINE_IMAGE=${c.alpineImage}"]) {
                                sh '''U=$(id -u); G=$(id -g); docker volume create jenkins-m2 >/dev/null
                                      docker run --rm -v jenkins-m2:/m2 "$ALPINE_IMAGE" sh -c "mkdir -p /m2/repository && [ \\"\\$(stat -c %u:%g /m2/repository)\\" = $U:$G ] || chown -R $U:$G /m2"'''
                            }
                        }
                    }
                }
            }
            stage('Resolve version') {
                steps {
                    script {
                        env.POM_VERSION = sh(returnStdout: true, script: '''sed -n '/<parent>/,/<\\/parent>/d; s:.*<version>\\(.*\\)</version>.*:\\1:p' pom.xml | head -1''').trim()
                        env.LIB_VERSION = kind == 'release' ? tagName.substring(1) : env.POM_VERSION
                        echo "${c.name}: ${kind} — ${tagName ?: env.BRANCH_NAME} — pom ${env.POM_VERSION} — phát hành ${env.LIB_VERSION}"
                        if (kind == 'main' && !env.POM_VERSION.endsWith('-SNAPSHOT'))
                            echo "pom đang là ${env.POM_VERSION} (không phải SNAPSHOT) — main chỉ verify; bản chính thức phát hành bằng tag v${env.POM_VERSION}"
                    }
                }
            }
            stage('Verify') {
                when { expression { kind in ['branch', 'other-tag'] || (kind == 'main' && !env.POM_VERSION.endsWith('-SNAPSHOT')) } }
                steps { script { mvn('clean verify', c.readCredentialsId) } }
            }
            stage('Publish snapshot') {
                when { expression { kind == 'main' && env.POM_VERSION.endsWith('-SNAPSHOT') } }
                steps { script { mvn('clean deploy', c.registryCredentialsId) } }
            }
            stage('Publish release') {
                when { expression { kind == 'release' } }
                steps {
                    script {
                        // đặt version trong workspace (không commit lại Git) rồi phát hành vào maven-releases
                        mvn("versions:set -DnewVersion=${env.LIB_VERSION} -DgenerateBackupPoms=false -DprocessAllModules=true", c.readCredentialsId)
                        mvn('clean deploy', c.registryCredentialsId)
                    }
                }
            }
        }
        post {
            always { junit allowEmptyResults: true, testResults: '**/target/surefire-reports/*.xml' }
        }
    }
}
