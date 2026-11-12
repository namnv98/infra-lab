# demo-gitops

Trạng thái mong muốn của các service trên k3s. Argo CD theo dõi repo này; **không sửa cụm bằng tay**.

```
envs/<env>/<service>.yaml   MỘT file = MỘT Application "<service>-<env>" (ApplicationSet demo-services tự tạo)
                              chartVersion  chart <service> trên Nexus helm-hosted (Jenkins nâng khi chart mới)
                              image.tag     image của service (Jenkins cập nhật)
                              config        biến môi trường riêng của service → ConfigMap <svc>-env (envFrom)
                              app           GIÁ TRỊ cho file config — khung file nằm trong chart (helm-charts/<svc>/config/*)
                              configFiles   (hiếm) file thêm ngoài khung
                              secrets       giá trị ĐÃ MÃ HOÁ (Sealed Secrets) → Secret <svc>-secret → biến môi trường
                              còn lại       giá trị riêng môi trường (env, replicas, ingress.host…)
argocd/applicationset.yaml  sinh Application từ envs/*/*.yaml
argocd/project.yaml         AppProject demo: chỉ repo này + Nexus helm-hosted, chỉ namespace demo-*
bootstrap/root.yaml         áp dụng 1 lần lên cụm (app-of-apps)
```

| Môi trường | Ai cập nhật | Argo CD |
|---|---|---|
| `dev` | Jenkins, mỗi build nhánh `dev` của service | tự sync |
| `staging` (UAT) | Jenkins, khi đánh tag `vX.Y.Z` | tự sync |
| `production` | Người có quyền merge MR `promote/production-<svc>` (Jenkins mở cùng lúc khi đánh tag `vX.Y.Z`; merge sau khi UAT ổn) | **không tự sync**: vào Argo CD xem diff rồi bấm **Sync** |

- **Thêm service:** chart `helm-charts/<svc>/` lên Nexus, rồi thêm `envs/<env>/<svc>.yaml` (có `chartVersion`).
- **Thêm môi trường:** thêm thư mục `envs/<env>/`. App deploy vào namespace `demo-<env>`.
- **Cấu hình 2 lớp:** (1) riêng service: `config` (env) và `app` (giá trị cho file config trong chart) (2) secret: `secrets`. Khoá trùng: secret thắng.
- **Đổi cấu hình service** (`config`, `app`, `secrets`): pod tự khởi động lại nhờ checksum. Không để mật khẩu/token trong `config`.
- **Thêm / đổi secret** (chart ≥ 0.5.0): `scripts/seal.sh <env> <svc> DB_PASSWORD` (cần `kubeseal` v0.40.0; giá trị nhập ẩn), rồi dán dòng in ra vào `secrets:` của `envs/<env>/<svc>.yaml`. Bản mã hoá chỉ dùng được cho đúng môi trường và service đó; Git không chứa giá trị thật. Public cert: `sealed-secrets-pub-cert.pem`. Private key chỉ nằm trên cụm (`kube-system`, controller `sealed-secrets-controller`) — **phải sao lưu ra nơi an toàn**, mất key là không giải mã lại được.
- **Kiểm tra tự động:** Jenkins job `demo-gitops` chạy trên mọi nhánh (`Jenkinsfile` → `gitopsPipeline()`): render chart với values của từng môi trường đúng như Argo CD, kiểm tra schema Kubernetes và image có trên Nexus. MR `promote/*` đỏ thì đừng merge.
- **Rollback:** revert commit trong `envs/`. Production nhớ bấm Sync.

Mỗi môi trường một host (`demo-dev`, `demo-staging`, `demo-production` .34.124.251.119.nip.io): `/` → demo-frontend, `/api` → demo-backend.
