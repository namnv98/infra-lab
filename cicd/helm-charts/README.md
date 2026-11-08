# helm-charts

Helm chart của **từng service**, lưu tập trung ở repo này. Repo source code không chứa gì về deploy. Chart được phát hành lên Nexus `helm-hosted` (http://10.50.16.3:8081/repository/helm-hosted/).

| Chart | Service |
|---|---|
| `demo-backend/` | Spring Boot API (`/api`, actuator probes, UID 10001) |
| `demo-frontend/` | React + nginx (`/`, UID 101) |
| `env-commons/` | ConfigMap `common-config` (+ `common-files`) dùng chung cho mọi service của một môi trường |

Mỗi chart độc lập, có đủ template Deployment, Service, Ingress, ConfigMap. Từ 0.4.0: `config` (biến môi trường) và `configFiles` (file mount ở `configMountPath`); khai báo theo môi trường trong `demo-gitops/envs/`. Từ 0.6.0: **khung file config nằm trong chart** (`config/*`, render bằng `tpl` với giá trị `.Values.app`), service tự `envFrom` ConfigMap `common-config`. Từ 0.5.0: `secrets` (bản mã hoá Sealed Secrets) → SealedSecret `<svc>-secret` → `envFrom`.

**Thêm service:** copy một chart có sẵn sang thư mục mới, đổi `name` trong `Chart.yaml` và `values.yaml`.

**Phát hành:** sửa chart rồi **tăng `version` trong `Chart.yaml`** (theo semver), merge vào `main`. Jenkins (`helmChartPipeline`) lint, đóng gói và đẩy **chart có version mới** lên Nexus; chart không đổi thì bỏ qua. Version đã có trên Nexus thì không ghi đè được: nếu quên tăng version, Jenkins báo lỗi.

**Dùng version mới — tự động:** khi một chart ứng dụng có version mới được đẩy lên Nexus, Jenkins tự commit `targetRevision` mới vào `demo-gitops/argocd/<service>-staging.yaml`, và mở MR *Promote production: chart <service> …*. Merge MR thì production nhận chart mới. Giá trị riêng từng môi trường (env, replicas, image tag, host) nằm ở `demo-gitops/envs/<env>/<service>.yaml`.
