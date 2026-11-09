/**
 * Pipeline cho thư viện Maven (jar) — không build image, không deploy lên cụm.
 *
 * @Library ('cicd-lib') _
 *   mavenLibPipeline(name: 'demo-lib')
 *
 * Mọi nhánh / MR : mvn verify
 * releaseBranch  : mvn deploy → Nexus (version -SNAPSHOT → maven-snapshots, còn lại → maven-releases)
 * Maven chạy trong container (mavenImage); cache ~/.m2 dùng chung qua docker volume "jenkins-m2".
 *
 * Tham số: name (bắt buộc), mavenImage 'maven:3.9-eclipse-temurin-21'; credential / Nexus / releaseBranch mặc định ở vars/cicdConfig.groovy
 */
def call(Map cfg) {
    assert cfg.name: 'mavenLibPipeline cần name'
    def d = cicdConfig()
    def c = [mavenImage: 'maven:3.9-eclipse-temurin-21', credentialsId: d.registryCredentialsId, nexusUrl: d.nexusUrl, releaseBranch: d.releaseBranch] + cfg
    def mvn = { String goals ->
        withMavenSettings(credentialsId: c.credentialsId, nexusUrl: c.nexusUrl) { s ->
            sh """docker run --rm -u \$(id -u):\$(id -g) -e MAVEN_CONFIG=/m2 -e HOME=/tmp \\
              -v jenkins-m2:/m2 -v "\$PWD":/src -v '${s}':/tmp/settings.xml:ro -w /src \\
              ${c.mavenImage} mvn -B -ntp -U -s /tmp/settings.xml -Dmaven.repo.local=/m2/repository ${goals}"""
        }
    }

    pipeline {
        agent any
        options {
            disableConcurrentBuilds()
            timeout(time: 30, unit: 'MINUTES')
            buildDiscarder(logRotator(numToKeepStr: '20'))
        }
        stages {
            stage('Prepare Maven cache') {
                steps {
                    // volume cache thuộc root khi mới tạo → chuyển cho user của Jenkins
                    sh 'U=$(id -u); G=$(id -g); docker volume create jenkins-m2 >/dev/null && docker run --rm -v jenkins-m2:/m2 alpine sh -c "mkdir -p /m2/repository && chown -R $U:$G /m2"'
                }
            }
            stage('Verify') {
                when { expression { env.BRANCH_NAME != c.releaseBranch } }
                steps { script { mvn('verify') } }
            }
            stage('Publish to Nexus') {
                when { expression { env.BRANCH_NAME == c.releaseBranch } }
                steps { script { mvn('deploy') } }
            }
        }
        post {
            always { junit allowEmptyResults: true, testResults: 'target/surefire-reports/*.xml' }
        }
    }
}
