/**
 * Pipeline cho repo GitOps: mọi nhánh (main, promote/*, nhánh sửa tay) đều được kiểm tra bằng gitopsValidate().
 *   @Library('cicd-lib') _
 *   gitopsPipeline()
 * Nhánh promote/* (MR do Jenkins mở) → biết MR hỏng TRƯỚC khi merge; main → phát hiện ngay commit làm hỏng môi trường.
 */
def call(Map cfg = [:]) {
    def c = cicdConfig() + [timeoutMinutes: 15] + cfg
    pipeline {
        agent any
        options {
            disableConcurrentBuilds()
            timeout(time: c.timeoutMinutes, unit: 'MINUTES')
            buildDiscarder(logRotator(numToKeepStr: '30'))
        }
        stages {
            stage('Validate environments') {
                steps { script { gitopsValidate(c) } }
            }
        }
    }
}
