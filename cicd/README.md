# Luồng CI/CD demo: Java lib + Spring Boot + React

```
dev push ─▶ GitLab namnv-group1/<repo> ──(webhook, quét dự phòng 1 giờ)──▶ Jenkins (VM jenkins) — Jenkinsfile gọi Shared Library cicd-lib
                                                                     │
  demo-lib       mavenLibPipeline : mvn verify → (main) mvn deploy ──▶ Nexus maven-snapshots
  demo-backend   servicePipeline  : test + build image (Maven kéo demo-lib từ Nexus qua BuildKit secret)
  demo-frontend  servicePipeline  : test (vitest) + vite build + image nginx
                                    (main) push Nexus docker 10.50.16.3:8082/<service>:<commit>
                                                                     ▼
            GitLab namnv-group1/demo-gitops ◀── commit tag dev / staging (thẳng main) + MR "Promote production" (tag vX.Y.Z)
                        │  (values + phiên bản chart)
  helm-charts   helmChartPipeline: helm lint → (main) package + push ──▶ Nexus helm-hosted (<service>-<semver>.tgz)
                        │                                                       │
                        ▼ Argo CD (k3s, app-of-apps demo-root) ◀── chart ───────┘
                          <service>-staging tự sync, <service>-production khi merge MR
```

| Thư mục | Repo GitLab | Nội dung |
|---|---|---|
| `demo-lib/` | `demo-lib` | Thư viện Maven (Java 21), `Jenkinsfile`: `mavenLibPipeline` |
| `demo-backend/` | `demo-backend` | Spring Boot 4.0.9, Java 21, dùng `demo-lib`; API `/api/hello`, `/api/info`, actuator |
| `demo-frontend/` | `demo-frontend` | React 18, Vite, TypeScript, React Router, Tailwind, axios; nginx không chạy root |
| `jenkins-shared-lib/` | `jenkins-shared-lib` | Global Pipeline Library `cicd-lib` |
| `helm-charts/` | `helm-charts` | Chart **riêng từng service** (`demo-backend/`, `demo-frontend/`), lưu tập trung, semver, phát hành lên Nexus `helm-hosted` bằng `helmChartPipeline`. Repo source không chứa gì về deploy |
| `gitops/` | `demo-gitops` | `envs/<env>/<service>.yaml` (chỉ giá trị khác giữa môi trường + image tag) + Application Argo CD (chart `<service>@<version>` từ Nexus) |

| Môi trường | URL | |
|---|---|---|
| Staging | http://demo-staging.34.124.251.119.nip.io | `/` → frontend, `/api` → backend, 1 replica |
| Production | http://demo-production.34.124.251.119.nip.io | 2 replica, deploy khi merge MR promote |
| Jenkins | http://34.101.197.45:8080 | job `demo-lib`, `demo-backend`, `demo-frontend` (Multibranch) |
| Argo CD | http://34.124.251.119:32080 | project `demo` |
| Nexus | http://34.101.95.117:8081 | `maven-snapshots` / `maven-releases`; `helm-hosted` (allow_once); docker `docker-hosted` :8082 |

## Làm việc hằng ngày

| Sự kiện | Jenkins | Môi trường |
|---|---|---|
| Push nhánh khác / MR | test + build image (không push) | — |
| Merge vào `dev` | test → build image `<commit>` → push Nexus → sửa `envs/dev/<svc>.yaml` | **dev** tự sync |
| Merge `dev` → `main` | image `<commit>` đã có (fast-forward) → dùng lại; chưa có (merge commit) → test → build → push. Không deploy | — |
| Tag `vX.Y.Z` trên `main` | **không build lại**: kiểm tra commit nằm trên `main` → gắn tên `X.Y.Z` cho image `<commit>` → sửa `envs/staging/` + mở / cập nhật MR `promote/production-<svc>` (tag ngoài main / hotfix → lỗi) | **staging (UAT)** tự sync |
| UAT ổn → merge MR *Promote production* | — | **production**: vào Argo CD xem diff, bấm **Sync** |
| Push nhánh `hotfix/*` / `release/*` | test → build → push image `<commit>` (không deploy dev) — rồi đánh tag release trên nhánh đó | — |
| Lib: merge `main` (pom `-SNAPSHOT`) / tag `vX.Y.Z` | `mvn clean deploy` → `maven-snapshots` / đặt version X.Y.Z → `maven-releases` | — |
| Chart mới (`helm-charts`, tăng version) | đẩy lên Nexus → sửa `chartVersion` ở `envs/dev/` → mở MR staging + production | dev tự sync |

- **Nhánh:** `feature/*` → MR vào `dev` (deploy dev) → MR `dev` → `main` (nên bật *Fast-forward merge* để main dùng lại đúng image đã chạy ở dev) → đánh tag trên `main`.
- **Ví dụ phát hành:** `git checkout main && git pull && git tag -a v1.4.0 -m "…" && git push origin v1.4.0` → UAT tự lên → UAT ổn thì merge MR `promote/production-<svc>` → Sync trên Argo CD. UAT lỗi: sửa ở `dev`, merge `main`, tag `v1.4.1` (MR prod được đè, không merge nhầm bản lỗi).
- **Service mới:** repo source có Dockerfile (stage `test`) và `Jenkinsfile` với `servicePipeline(name: '<svc>')`; thêm chart `helm-charts/<svc>/`; thêm `demo-gitops/envs/{dev,staging,production}/<svc>.yaml` (ApplicationSet tự tạo app); tạo job Multibranch (bật build tag).
- **Rollback:** revert commit trong `demo-gitops/envs/<env>/`. Production nhớ bấm Sync.

## Credential (không nằm trong repo)

Credential của Jenkins được **khai báo qua JCasC** ở `/etc/jenkins/casc/cicd-credentials.yaml` (bí mật đọc từ `/etc/jenkins/secrets/`). Tạo tay qua giao diện hay script thì JCasC sẽ **xoá** khi Jenkins restart.


| Gì | Ở đâu |
|---|---|
| Deploy key `jenkins`: đọc các repo code + `jenkins-shared-lib`, ghi `demo-gitops` | Jenkins `gitlab-app-ssh`, `gitlab-gitops-ssh`; gốc `~/.cicd/jenkins_gitlab` |
| Deploy key `argocd`: chỉ đọc `demo-gitops` | Secret `argocd/repo-demo-gitops`; gốc `~/.cicd/argocd_gitlab` |
| Deploy key `dev-push`: ghi các repo code (dùng để test) | `~/.cicd/dev_gitlab`. Xoá trên GitLab khi không cần |
| Nexus `cicd` (docker-push + maven-deploy + helm-push) / `k3s-pull` | Jenkins `nexus-ci` / `/etc/rancher/k3s/registries.yaml` trên 3 node; gốc `~/.cicd/nexus_*` |
| Nexus `argocd-helm` (chỉ đọc `helm-hosted`) | Secret `argocd/repo-nexus-helm`; gốc `~/.cicd/nexus_argocd_helm` |

## Giới hạn

- **Webhook:** repo code → Jenkins `/git/notifyCommit` (token `~/.cicd/jenkins_notify_token`); `demo-gitops` → Argo CD `/api/webhook` (secret `~/.cicd/argocd_webhook_secret` = `webhook.gitlab.secret` trong `argocd-secret`). Tạo / cập nhật bằng `scripts/gitlab-webhooks.sh` (cần `~/.cicd/gitlab_token`, scope api). Jenkins vẫn quét dự phòng mỗi 1 giờ, Argo CD mỗi 3 phút.
- **Không báo trạng thái build lên GitLab:** GitLab Free không cho tạo project access token.
- **Nexus và Jenkins chạy HTTP**, registry chỉ dùng trong VPC (`10.50.16.3`).
- **Frontend tải npm package trực tiếp từ npmjs**, vì Nexus chưa có npm proxy.
