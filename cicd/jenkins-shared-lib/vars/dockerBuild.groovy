/**
 * Build Docker image (BuildKit).
 *   dockerBuild(image: '10.50.16.3:8082/demo-app', tag: 'abc123', buildArgs: [VERSION: 'abc123'])
 *   dockerBuild(image: 'demo-app-test', tag: 'abc123', target: 'test', pull: true)
 *   dockerBuild(..., secrets: [maven_settings: '/path/settings.xml'])   // RUN --mount=type=secret,id=maven_settings
 * Trả về "<image>:<tag>".
 */
def call(Map cfg) {
    def ref = "${cfg.image}:${cfg.tag}"
    def args = (cfg.buildArgs ?: [:]).collect { k, v -> "--build-arg ${k}=${v}" }.join(' ')
    def secrets = (cfg.secrets ?: [:]).collect { k, v -> "--secret id=${k},src=${v}" }.join(' ')
    def target = cfg.target ? "--target ${cfg.target}" : ''
    def pull = cfg.pull ? '--pull' : ''
    sh "DOCKER_BUILDKIT=1 docker build ${pull} ${target} ${args} ${secrets} -t ${ref} ${cfg.context ?: '.'}"
    return ref
}
