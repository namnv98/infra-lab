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
| `servicePipeline(...)` | Stage: Resolve version → Verify release candidate → Retag image → Test → Build image → Push image → GitOps: dev / staging / production (MR). Nhánh: test + build. `main`: push image `<commit>` → deploy dev. Tag `vX.Y.Z-rc.N`: gắn tên cho image `<commit>` (không build lại) → deploy UAT. Tag `vX.Y.Z` (commit phải có tag rc): gắn tên `X.Y.Z` → mở / cập nhật MR production. Tag rc / release trên commit chưa build ở main → lỗi |
| `helmChartPipeline()` | Repo chart tập trung: lint; ở main phát hành version mới lên Nexus → nâng `chartVersion` dev, mở MR staging + production |
| `helmPublish(charts, push)` | dependency update, helm lint/template (library chart chỉ lint); `push: true` thì package + đẩy Nexus `helm-hosted` (trùng version, nội dung khác → lỗi); trả về các chart ứng dụng vừa phát hành |
| `mavenLibPipeline(...)` | `mvn verify`; ở main thì `mvn deploy` lên Nexus (maven-snapshots / maven-releases theo version trong pom) |
| `gitopsUpdate(app, env, mode: push\|mr, repo, tag, kind: image\|chart)` | Sửa `image.tag` / `chartVersion` trong `envs/<env>/<app>.yaml` của repo GitOps. `push`: lên main (rebase + thử lại). `mr`: nhánh cố định `promote/<env>-<app>[-chart]`, mỗi env + app một MR, bản mới đè MR đang mở |
| `dockerBuild(image, tag, target?, buildArgs?, secrets?, pull?)` | `docker build` qua BuildKit; `secrets` cho `RUN --mount=type=secret` |
| `dockerPush(image, tag, credentialsId)` | push image |
| `dockerRetag(image, from, to, credentialsId)` | gắn thêm tên cho image có sẵn trên registry (build once); không có image nguồn → lỗi |
| `withRegistryLogin(registry, credentialsId) { }` | đăng nhập registry trong `DOCKER_CONFIG` tạm riêng của build (build song song không logout lẫn nhau), xoá khi xong |
| `withMavenSettings { path -> }` | `settings.xml` tạm: mirror → Nexus `maven-public`, server `nexus` (credential `nexus-ci`) |
| `cicdConfig()` | **mặc định dùng chung**: registry, Nexus, repo GitOps, credential, nhánh release, tên môi trường. Sửa ở đây là áp dụng cho mọi repo; Jenkinsfile truyền tham số để ghi đè |

Pom thư viện cần có `distributionManagement` với id là `nexus`, trỏ tới `…/repository/maven-releases/` và `…/maven-snapshots/`.
