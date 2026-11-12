/**
 * Kiểm tra repo GitOps (chạy trong workspace của repo đó) — xem resources/cicd/gitops-validate.sh.
 *   gitopsValidate()
 * Dùng credential Nexus CHỈ ĐỌC (helm-hosted + docker). Mặc định lấy từ cicdConfig().
 */
def call(Map cfg = [:]) {
    def c = cicdConfig() + cfg
    writeFile file: "${env.WORKSPACE}@tmp/gitops-validate.sh", text: libraryResource('cicd/gitops-validate.sh')
    withRegistryLogin(registry: c.registry, credentialsId: c.readCredentialsId) {
        withCredentials([usernamePassword(credentialsId: c.readCredentialsId, usernameVariable: 'NEXUS_USER', passwordVariable: 'NEXUS_PASS')]) {
            withEnv(["NEXUS_URL=${c.nexusUrl}", "REGISTRY=${c.registry}", "NAMESPACE_PREFIX=${c.gitopsNamespacePrefix}",
                     "HELM_IMAGE=${c.helmImage}", "KUBECONFORM_IMAGE=${c.kubeconformImage}", "CRANE_IMAGE=${c.craneImage}", "ALPINE_IMAGE=${c.alpineImage}",
                     "INSECURE=${c.registryInsecure ? '--insecure' : ''}"]) {
                sh 'bash "$WORKSPACE@tmp/gitops-validate.sh"'
            }
        }
    }
}
