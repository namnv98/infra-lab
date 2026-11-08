# helm-charts

Helm chart của **từng service**, lưu tập trung ở repo này. Repo source code không chứa gì về deploy. Chart được phát hành lên Nexus `helm-hosted` (http://10.50.16.3:8081/repository/helm-hosted/).

| Chart | Loại | Nội dung |
|---|---|---|
| `web-lib/` | library | Template dùng chung: Deployment, Service, Ingress (`web-lib.all`). Sửa ở đây là áp dụng cho mọi service khi service nâng chart |
| `demo-backend/` | ứng dụng | Spring Boot API (`/api`, actuator probes, UID 10001), dùng `web-lib` |
| `demo-frontend/` | ứng dụng | React + nginx (`/`, UID 101), dùng `web-lib` |

Chart ứng dụng chỉ gồm `Chart.yaml` (dependency `web-lib` qua `file://../web-lib`), `values.yaml` (mặc định của service) và `templates/app.yaml` = `{{ include "web-lib.all" . }}`. Service cần thêm resource riêng thì thêm template bên cạnh. Khi đóng gói, `web-lib` được nhúng vào `.tgz` của service, nên Argo CD không cần biết đến nó.

**Thêm service:** copy `demo-backend/` sang thư mục mới, đổi `name` trong `Chart.yaml` và `values.yaml`.

**Sửa template chung:** sửa `web-lib`, tăng version của nó, rồi tăng `dependencies[].version` **và** `version` của từng chart service muốn nhận thay đổi.

**Phát hành:** sửa chart rồi **tăng `version` trong `Chart.yaml`** (theo semver), merge vào `main`. Jenkins (`helmChartPipeline`) lint, đóng gói và đẩy **chart có version mới** lên Nexus; chart không đổi thì bỏ qua. Version đã có trên Nexus thì không ghi đè được: nếu quên tăng version, Jenkins báo lỗi.

**Dùng version mới — tự động:** khi một chart ứng dụng có version mới được đẩy lên Nexus, Jenkins tự commit `targetRevision` mới vào `demo-gitops/argocd/<service>-staging.yaml`, và mở MR *Promote production: chart <service> …*. Merge MR thì production nhận chart mới. Giá trị riêng từng môi trường (env, replicas, image tag, host) nằm ở `demo-gitops/envs/<env>/<service>.yaml`.
