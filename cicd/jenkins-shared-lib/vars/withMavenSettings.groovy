/**
 * Sinh settings.xml tạm (mirror mọi repo → Nexus maven-public, server "nexus" có user/pass) rồi gọi body(path).
 * File bị xoá ngay sau khi body chạy xong.
 *   withMavenSettings { settings -> ... }                                      // credential CHỈ ĐỌC (readCredentialsId)
 *   withMavenSettings(credentialsId: 'nexus-ci') { settings -> mvn deploy }   // credential GHI — chỉ dùng ở main / tag
 * Mặc định lấy từ cicdConfig().
 */
def call(Map cfg = [:], Closure body) {
    def c = cicdConfig()
    def nexus = cfg.nexusUrl ?: c.nexusUrl
    def path = "${env.WORKSPACE}@tmp/maven-settings-${env.BUILD_NUMBER}.xml"
    withCredentials([usernamePassword(credentialsId: cfg.credentialsId ?: c.readCredentialsId, usernameVariable: 'NEXUS_USER', passwordVariable: 'NEXUS_PASS')]) {
        try {
            writeFile file: path, text: """<settings>
  <servers>
    <server><id>nexus</id><username>${xmlEscape(env.NEXUS_USER)}</username><password>${xmlEscape(env.NEXUS_PASS)}</password></server>
  </servers>
  <mirrors>
    <mirror><id>nexus</id><mirrorOf>*</mirrorOf><url>${nexus}/repository/maven-public/</url></mirror>
  </mirrors>
  <profiles>
    <profile>
      <id>nexus</id>
      <repositories><repository><id>central</id><url>http://central</url>
        <releases><enabled>true</enabled></releases><snapshots><enabled>true</enabled></snapshots></repository></repositories>
      <pluginRepositories><pluginRepository><id>central</id><url>http://central</url>
        <releases><enabled>true</enabled></releases><snapshots><enabled>true</enabled></snapshots></pluginRepository></pluginRepositories>
    </profile>
  </profiles>
  <activeProfiles><activeProfile>nexus</activeProfile></activeProfiles>
</settings>
"""
            body(path)
        } finally {
            sh "rm -f '${path}'"
        }
    }
}

@NonCPS
private static String xmlEscape(String s) {
    s.replace('&', '&amp;').replace('<', '&lt;').replace('>', '&gt;').replace('"', '&quot;').replace("'", '&apos;')
}
