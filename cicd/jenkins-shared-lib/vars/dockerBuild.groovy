/**
 * Build Docker image.
 *   dockerBuild(image: '10.50.16.3:8082/demo-app', tag: 'abc123', buildArgs: [VERSION: 'abc123'])
 *   dockerBuild(image: 'demo-app-test', tag: 'abc123', target: 'test', pull: true)   // chạy stage test của Dockerfile
 * Trả về "<image>:<tag>".
 */
def call(Map cfg) {
  def ref    = "${cfg.image}:${cfg.tag}"
  def args   = (cfg.buildArgs ?: [:]).collect { k, v -> "--build-arg ${k}=${v}" }.join(' ')
  def target = cfg.target ? "--target ${cfg.target}" : ''
  def pull   = cfg.pull ? '--pull' : ''
  sh "docker build ${pull} ${target} ${args} -t ${ref} ${cfg.context ?: '.'}"
  return ref
}
