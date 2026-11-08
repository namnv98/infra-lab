# demo-gitops

Trạng thái mong muốn của các service trên k3s. Argo CD theo dõi repo này; **không sửa cụm bằng tay**.

```
envs/<env>/<service>.yaml   MỘT file = MỘT Application "<service>-<env>" (ApplicationSet demo-services tự tạo)
                              chartVersion  chart <service> trên Nexus helm-hosted (Jenkins nâng khi chart mới)
                              image.tag     image của service (Jenkins cập nhật)
                              config        biến môi trường → ConfigMap <svc>-env (envFrom)
                              configFiles   file → ConfigMap <svc>-files, mount /config (backend: Spring tự đọc)
                              còn lại       giá trị riêng môi trường (env, replicas, ingress.host…)
argocd/applicationset.yaml  sinh Application từ envs/*/*.yaml
argocd/project.yaml         AppProject demo: chỉ repo này + Nexus helm-hosted, chỉ namespace demo-*
bootstrap/root.yaml         áp dụng 1 lần lên cụm (app-of-apps)
```

| Môi trường | Ai cập nhật | Argo CD |
|---|---|---|
| `dev` | Jenkins, mỗi build `main` | tự sync |
| `staging` (UAT) | Jenkins, khi đánh tag `vX.Y.Z-rc.N` | tự sync |
| `production` | Người có quyền (MR do Jenkins mở) | **không tự sync**: vào Argo CD xem diff rồi bấm **Sync** |

- **Thêm service:** chart `helm-charts/<svc>/` lên Nexus, rồi thêm `envs/<env>/<svc>.yaml` (có `chartVersion`).
- **Thêm môi trường:** thêm thư mục `envs/<env>/`. App deploy vào namespace `demo-<env>`.
- **Đổi cấu hình app:** sửa `config` / `configFiles` trong `envs/<env>/<svc>.yaml` (chart ≥ 0.4.0). Pod tự khởi động lại nhờ checksum. **Không** để mật khẩu/token ở đây; secret cần SealedSecrets hoặc External Secrets.
- **Rollback:** revert commit trong `envs/`. Production nhớ bấm Sync.

Mỗi môi trường một host (`demo-dev`, `demo-staging`, `demo-production` .34.124.251.119.nip.io): `/` → demo-frontend, `/api` → demo-backend.
