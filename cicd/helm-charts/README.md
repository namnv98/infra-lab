# helm-charts

Helm chart của **từng service**, lưu tập trung ở repo này. Repo source code không chứa gì về deploy. Chart được phát hành lên Nexus `helm-hosted` (http://10.50.16.3:8081/repository/helm-hosted/).

| Chart | Service |
|---|---|
| `demo-backend/` | Spring Boot API (`/api`, actuator probes, UID 10001) |
| `demo-frontend/` | React + nginx (`/`, UID 101) |

**Thêm service:** copy một chart có sẵn sang thư mục mới, đổi `name` trong `Chart.yaml` và `values.yaml`.

**Phát hành:** sửa chart rồi **tăng `version` trong `Chart.yaml`** (theo semver), merge vào `main`. Jenkins (`helmChartPipeline`) lint, đóng gói và đẩy **chart có version mới** lên Nexus; chart không đổi thì bỏ qua. Version đã có trên Nexus thì không ghi đè được: nếu quên tăng version, Jenkins báo lỗi.

**Dùng version mới:** sửa `targetRevision` trong `demo-gitops/argocd/<service>-<env>.yaml` (đổi staging trước, production sau qua MR). Giá trị riêng từng môi trường (env, replicas, image tag, host) nằm ở `demo-gitops/envs/<env>/<service>.yaml`.
