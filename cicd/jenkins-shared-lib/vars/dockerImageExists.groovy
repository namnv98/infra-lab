/**
 * Image đã có trên registry chưa (không kéo image về).
 *   if (dockerImageExists(image: '10.50.16.3:8082/demo-backend', tag: 'a1b2c3d4')) { ... }
 * Chưa có → false; lỗi khác (mạng, quyền) → dừng build với lỗi đó.
 */
def call(Map cfg) {
    def c = cicdConfig() + cfg
    def registry = cfg.registry ?: cfg.image.tokenize('/')[0]
    def rc = 0
    withRegistryLogin(registry: registry, credentialsId: c.credentialsId ?: c.readCredentialsId) {
        withEnv(["REF=${cfg.image}:${cfg.tag}", "CRANE_IMAGE=${c.craneImage}", "INSECURE=${c.registryInsecure ? '--insecure' : ''}"]) {
            rc = sh(returnStatus: true, script: '''#!/bin/bash
                set -u
                crane() { docker run --rm --network host -u "$(id -u):$(id -g)" -v "$DOCKER_CONFIG:/cfg:ro" -e DOCKER_CONFIG=/cfg "$CRANE_IMAGE" "$@"; }
                err=$(mktemp); trap 'rm -f "$err"' EXIT
                if digest=$(crane digest $INSECURE "$REF" 2>"$err"); then echo "Đã có $REF ($digest)"; exit 0; fi
                grep -qE 'MANIFEST_UNKNOWN|NAME_UNKNOWN' "$err" && exit 2
                cat "$err"; exit 1
            ''')
        }
    }
    if (rc == 1) error("Không kiểm tra được ${cfg.image}:${cfg.tag} trên registry (xem lỗi ở trên)")
    return rc == 0
}
