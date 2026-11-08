# jenkins-shared-lib (`cicd-lib`)

Jenkins Shared Library dùng chung cho mọi repo. Trong Jenkins nó được khai báo là Global Pipeline Library tên `cicd-lib`, mặc định lấy nhánh `main`.

```groovy
@Library('cicd-lib') _                       // hoặc @Library('cicd-lib@v1') để khoá phiên bản bằng tag

// service (Spring Boot, React, Go…): Dockerfile có stage "test"
servicePipeline(name: 'demo-backend', mavenSettings: true)

// thư viện Maven: verify ở mọi nhánh, deploy lên Nexus khi ở main
mavenLibPipeline(name: 'demo-lib')
```

| Hàm | Việc |
|---|---|
| `servicePipeline(...)` | test → build image → (main) push Nexus → cập nhật staging → mở MR production. Repo service không chứa chart (chart tập trung ở `helm-charts`) |
| `helmPublish(charts, push)` | dependency update, helm lint/template (library chart chỉ lint); `push: true` thì package + đẩy Nexus `helm-hosted` (trùng version, nội dung khác → lỗi); trả về các chart ứng dụng vừa phát hành |
| `helmChartPipeline()` | repo chart tập trung: lint; ở main thì phát hành version mới lên Nexus, **tự nâng chart staging + mở MR production** trong repo GitOps |
| `mavenLibPipeline(...)` | `mvn verify`; ở main thì `mvn deploy` lên Nexus (maven-snapshots / maven-releases) |
| `withMavenSettings { path -> }` | `settings.xml` tạm: mirror → Nexus `maven-public`, server `nexus` (credential `nexus-ci`) |
| `dockerBuild(image, tag, target?, buildArgs?, secrets?, pull?)` | `docker build` qua BuildKit; `secrets` cho `RUN --mount=type=secret` |
| `dockerPush(image, tag, credentialsId)` | login, push, logout |
| `gitopsUpdate(app, env, mode: push\|mr, repo, tag, kind: image\|chart)` | `image`: sửa tag trong `envs/<env>/<app>.yaml`; `chart`: sửa `targetRevision` trong `argocd/<app>-<env>.yaml`. Push lên main (có rebase + thử lại) hoặc mở MR |
| `goServicePipeline(...)` | tên cũ của `servicePipeline` |
| `cicdConfig()` | **mặc định dùng chung**: registry, Nexus, repo GitOps, credential, nhánh release. Sửa ở đây là áp dụng cho mọi repo; Jenkinsfile truyền tham số để ghi đè |

Pom thư viện cần có `distributionManagement` với id là `nexus`, trỏ tới `…/repository/maven-releases/` và `…/maven-snapshots/`.
