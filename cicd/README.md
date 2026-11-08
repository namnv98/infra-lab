# Luồng CI/CD demo-app

```
dev push ─▶ GitLab namnv-group1/demo-app ──(Jenkins quét mỗi 1 phút)──▶ Jenkins (VM jenkins)
                                                                        │ test (go vet/test trong Docker)
                                                                        │ build image
                                                                        │ main: push Nexus 10.50.16.3:8082/demo-app:<commit>
                                                                        ▼
            GitLab namnv-group1/demo-gitops ◀── commit tag staging (thẳng main) + MR "Promote production"
                        │
                        ▼ Argo CD (k3s, app-of-apps demo-root)
              demo-staging     — tự sync sau mỗi build main
              demo-production  — sync khi MR promote được merge
```

| Thành phần | Ở đâu | Ghi chú |
|---|---|---|
| Code app | `app/` → repo `demo-app` | Go, test, Dockerfile, `Jenkinsfile` (4 dòng, gọi `goServicePipeline`) |
| Shared Library | `jenkins-shared-lib/` → repo `jenkins-shared-lib` | Global Pipeline Library `cicd-lib` (main): `goServicePipeline`, `dockerBuild`, `dockerPush`, `gitopsUpdate` |
| GitOps | `gitops/` → repo `demo-gitops` | Helm chart, `envs/<env>/values.yaml`, Application Argo CD |
| CI | Jenkins `http://34.101.197.45:8080/job/demo-app/` | Multibranch; nhánh khác main chỉ test + build |
| Registry | Nexus `docker-hosted` (port 8082) | user `cicd` (push), `k3s-pull` (pull) |
| CD | Argo CD `http://34.124.251.119:32080` | project `demo`, chỉ deploy vào namespace `demo-*` |
| Staging | http://demo-staging.34.124.251.119.nip.io | 1 replica |
| Production | http://demo-production.34.124.251.119.nip.io | 2 replica |

## Làm việc hằng ngày

- **Service mới:** tạo repo, thêm Dockerfile có stage `test`, và `Jenkinsfile` gồm `@Library('cicd-lib') _` cộng `goServicePipeline(name: ..., gitopsRepo: ...)`. Sửa pipeline thì sửa trong `jenkins-shared-lib`, mọi service sẽ dùng bản mới ở lần build sau.

- **Thay đổi code:** push lên `demo-app`. Nếu là nhánh/MR thì Jenkins chỉ test và build. Nếu là `main` thì staging tự cập nhật sau khoảng 5 phút (Jenkins quét 1 phút + build ~2 phút + Argo CD kiểm tra Git tối đa 3 phút).
- **Lên production:** merge MR "Promote production: …" trong `demo-gitops`. Argo CD deploy ngay.
- **Rollback:** revert commit tương ứng trong `demo-gitops/envs/<env>/values.yaml`.
- **Không sửa cụm bằng tay.** Argo CD bật `selfHeal`, sẽ tự đưa cụm về đúng trạng thái trong Git.

## Credential (không nằm trong repo)

| Gì | Ở đâu |
|---|---|
| Deploy key `jenkins` (đọc `demo-app` + `jenkins-shared-lib`, ghi `demo-gitops`) | Jenkins credential `gitlab-app-ssh`, `gitlab-gitops-ssh`; bản gốc `~/.cicd/jenkins_gitlab` |
| Deploy key `argocd` (đọc `demo-gitops`) | Secret `argocd/repo-demo-gitops`; bản gốc `~/.cicd/argocd_gitlab` |
| Deploy key `dev-push` (ghi `demo-app` + `jenkins-shared-lib`, dùng để test) | `~/.cicd/dev_gitlab`. Xoá trên GitLab khi không cần |
| Nexus `cicd` / `k3s-pull` | Jenkins credential `nexus-ci` / `/etc/rancher/k3s/registries.yaml` trên 3 node; bản gốc `~/.cicd/nexus_*` |
| Token webhook `notifyCommit` | `~/.cicd/jenkins_notify_token` (webhook GitLab chưa tạo; đang dùng quét định kỳ) |

## Giới hạn

- **Không có webhook:** Jenkins quét GitLab mỗi 1 phút. Muốn build ngay khi push, tạo webhook trong `demo-app` → Settings → Webhooks, URL `http://34.101.197.45:8080/git/notifyCommit?url=git@gitlab.com:namnv-group1/demo-app.git&token=<~/.cicd/jenkins_notify_token>`, chỉ bật Push events, bỏ SSL verification.
- **Không báo trạng thái build lên GitLab:** GitLab Free không cho tạo project access token để Jenkins gọi API.
- **Registry Nexus chạy HTTP**, chỉ dùng trong VPC (`10.50.16.3`).
