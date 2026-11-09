/**
 * Build Docker image (BuildKit).
 *   dockerBuild(image: '10.50.16.3:8082/demo-app', tag: 'abc123', buildArgs: [VERSION: 'abc123'])
 *   dockerBuild(image: 'demo-app-test', tag: 'abc123', target: 'test', pull: true)
 *   dockerBuild(..., secrets: [maven_settings: '/path/settings.xml'])   // RUN --mount=type=secret,id=maven_settings
 * Trả về "<image>:<tag>".
 */
def call(Map cfg) {
    def ref = "${cfg.image}:${cfg.tag}"
    def args = ['docker', 'build']
    if (cfg.pull) args << '--pull'
    if (cfg.target) args += ['--target', cfg.target]
    (cfg.buildArgs ?: [:]).each { k, v -> args += ['--build-arg', "${k}=${v}"] }
    (cfg.secrets ?: [:]).each { k, v -> args += ['--secret', "id=${k},src=${v}"] }
    args += ['-t', ref, cfg.context ?: '.']
    sh "DOCKER_BUILDKIT=1 ${args.collect { shQuote(it as String) }.join(' ')}"
    return ref
}

@NonCPS
private static String shQuote(String s) {
    "'" + s.replace("'", "'\"'\"'") + "'"
}
