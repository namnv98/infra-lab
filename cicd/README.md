# Luồng CI/CD demo: Java lib + Spring Boot + React

```
dev push ─▶ GitLab namnv-group1/<repo> ──(Jenkins quét mỗi 1 phút)──▶ Jenkins (VM jenkins) — Jenkinsfile gọi Shared Library cicd-lib
                                                                     │
  demo-lib       mavenLibPipeline : mvn verify → (main) mvn deploy ──▶ Nexus maven-snapshots
  demo-backend   servicePipeline  : test + build image (Maven kéo demo-lib từ Nexus qua BuildKit secret)
  demo-frontend  servicePipeline  : test (vitest) + vite build + image nginx
                                    (main) push Nexus docker 10.50.16.3:8082/<service>:<commit>
                                                                     ▼
            GitLab namnv-group1/demo-gitops ◀── commit tag staging (thẳng main) + MR "Promote production"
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

- **Đổi code:** push lên repo. Nhánh khác `main` chỉ test và build. Nhánh `main` thì sau khoảng 5 phút staging tự cập nhật.
- **Lên production:** merge MR "Promote production: <service> …" trong `demo-gitops`.
- **Đổi thư viện:** push `demo-lib` lên `main` để deploy SNAPSHOT mới. Backend nhận bản mới ở lần build sau (`mvn -U`). Khi phát hành chính thức, bỏ `-SNAPSHOT` trong pom → deploy vào `maven-releases`, rồi tăng version trong backend.
- **Service mới:** repo source có Dockerfile (stage `test`) và `Jenkinsfile` gồm `@Library('cicd-lib') _` cộng `servicePipeline(name: '<svc>')`. Thêm chart `helm-charts/<svc>/`, rồi `envs/<env>/<svc>.yaml` và `argocd/<svc>-<env>.yaml` trong `demo-gitops`. Tạo job Multibranch trong Jenkins và bật deploy key `jenkins` cho repo.
- **Sửa chart:** sửa `helm-charts/<service>`, **tăng `version`** trong `Chart.yaml` rồi merge vào `main`. Jenkins đẩy chart lên Nexus; version đã có thì không ghi đè được. Sau đó đổi `targetRevision` trong `demo-gitops/argocd/<svc>-staging.yaml`, chạy thử, rồi đổi production qua MR.
- **Rollback:** revert commit tương ứng trong `demo-gitops/envs/` (image) hoặc `argocd/` (chart).

## Credential (không nằm trong repo)

| Gì | Ở đâu |
|---|---|
| Deploy key `jenkins`: đọc các repo code + `jenkins-shared-lib`, ghi `demo-gitops` | Jenkins `gitlab-app-ssh`, `gitlab-gitops-ssh`; gốc `~/.cicd/jenkins_gitlab` |
| Deploy key `argocd`: chỉ đọc `demo-gitops` | Secret `argocd/repo-demo-gitops`; gốc `~/.cicd/argocd_gitlab` |
| Deploy key `dev-push`: ghi các repo code (dùng để test) | `~/.cicd/dev_gitlab`. Xoá trên GitLab khi không cần |
| Nexus `cicd` (docker-push + maven-deploy + helm-push) / `k3s-pull` | Jenkins `nexus-ci` / `/etc/rancher/k3s/registries.yaml` trên 3 node; gốc `~/.cicd/nexus_*` |
| Nexus `argocd-helm` (chỉ đọc `helm-hosted`) | Secret `argocd/repo-nexus-helm`; gốc `~/.cicd/nexus_argocd_helm` |

## Giới hạn

- **Không có webhook:** Jenkins quét GitLab mỗi 1 phút. Webhook `notifyCommit` cần token, xem `~/.cicd/jenkins_notify_token`.
- **Không báo trạng thái build lên GitLab:** GitLab Free không cho tạo project access token.
- **Nexus và Jenkins chạy HTTP**, registry chỉ dùng trong VPC (`10.50.16.3`).
- **Frontend tải npm package trực tiếp từ npmjs**, vì Nexus chưa có npm proxy.
