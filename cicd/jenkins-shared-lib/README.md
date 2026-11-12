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
| `servicePipeline(...)` | Stage: Resolve version → Verify tag on main → Retag image → Test → Build image → Push image → GitOps: dev / staging / production (MR). Nhánh: test + build. `dev`: push image `<commit>` → môi trường dev. `main`, `hotfix/*`, `release/*`: image `<commit>` đã có thì dùng lại, chưa có thì build + push; không deploy. Tag `vX.Y.Z` (commit phải nằm trên main / hotfix / release): gắn tên `X.Y.Z` cho image `<commit>` (không build lại) → staging + MR production. Tag trên commit chưa có image → lỗi |
| `mavenLibPipeline(...)` | Nhánh: `mvn clean verify`. `main`: pom SNAPSHOT → `mvn clean deploy` (maven-snapshots); không phải SNAPSHOT → chỉ verify. Tag `vX.Y.Z`: đặt version X.Y.Z → `mvn clean deploy` (maven-releases) |
| `helmChartPipeline()` | Repo chart tập trung: lint; ở main phát hành version mới lên Nexus → nâng `chartVersion` dev, mở MR staging + production |
| `gitopsPipeline()` | Repo GitOps: mọi nhánh chạy `gitopsValidate()` — MR promote biết hỏng trước khi merge, main phát hiện ngay commit làm hỏng môi trường |
| `gitopsValidate()` | Với từng `envs/<env>/<svc>.yaml`: chart `chartVersion` có trên Nexus → `helm template` đúng như Argo CD → `kubeconform` → mọi image nội bộ có trên registry. Dùng credential chỉ đọc |
| `helmPublish(charts, push)` | dependency update, helm lint/template (library chart chỉ lint); `push: true` thì package + đẩy Nexus `helm-hosted` (trùng version, nội dung khác → lỗi); trả về các chart ứng dụng vừa phát hành |
| `gitopsUpdate(app, env, mode: push\|mr, tag, kind: image\|chart)` | Sửa đúng khoá `image.tag` / `chartVersion` trong `envs/<env>/<app>.yaml` của repo GitOps. `push`: lên main (rebase + thử lại). `mr`: nhánh cố định `promote/<env>-<app>[-chart]`, mỗi env + app một MR, bản mới đè MR đang mở |
| `dockerBuild(image, tag, target?, buildArgs?, secrets?, pull?)` | `docker build` qua BuildKit; `secrets` cho `RUN --mount=type=secret` |
| `dockerPush(image, tag, credentialsId)` | push image |
| `withToolRegistry { … }` | đăng nhập registry image công cụ (`toolRegistry`, Nexus :8083, user chỉ đọc) quanh các lệnh `docker run <maven/helm/alpine>` — không cần `docker login` tay trên máy Jenkins |
| `dockerImageExists(image, tag)` | image đã có trên registry chưa (crane, credential chỉ đọc) |
| `dockerRetag(image, from, to)` | gắn thêm tên cho image có sẵn **ngay trên registry** bằng crane (không kéo image về, giữ digest); không có image nguồn → lỗi rõ |
| `withRegistryLogin(registry, credentialsId) { }` | đăng nhập registry trong `DOCKER_CONFIG` tạm riêng của build, xoá khi xong |
| `withMavenSettings(credentialsId?) { path -> }` | `settings.xml` tạm: mirror → Nexus `maven-public`; mặc định credential **chỉ đọc** |
| `cicdConfig()` | **mặc định dùng chung**: registry, Nexus, credential (ghi / chỉ đọc), repo GitOps, nhánh, môi trường, image công cụ. Sửa ở đây là áp dụng cho mọi repo |

**Credential:** `nexus-read` (user `ci-read`, chỉ đọc maven-public / docker / helm) dùng cho test và build ở mọi nhánh; `nexus-ci` (ghi) chỉ dùng ở bước push / deploy của main, nhánh hotfix và tag. Lưu ý: multibranch chạy Jenkinsfile của chính nhánh, nên người push được nhánh vẫn có thể gọi credential theo ID — chỉ cho người tin cậy push lên repo.

Pom thư viện cần có `distributionManagement` với id là `nexus`, trỏ tới `…/repository/maven-releases/` và `…/maven-snapshots/`.
