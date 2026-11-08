# helm-charts

Helm chart dùng chung, phát hành lên Nexus `helm-hosted` (http://10.50.16.3:8081/repository/helm-hosted/).

| Chart | Dùng cho |
|---|---|
| `web-service/` | Service HTTP: Deployment + Service + Ingress (Spring Boot, React/nginx, …) |

**Phát hành:** sửa chart rồi **tăng `version` trong `Chart.yaml`** (theo semver), sau đó merge vào `main`. Jenkins lint, đóng gói và đẩy lên Nexus. Version đã có trên Nexus thì không ghi đè được (`allow_once`): nếu quên tăng version, Jenkins báo lỗi.

**Dùng version mới:** sửa `targetRevision` của chart trong `demo-gitops/argocd/<service>-<env>.yaml` (đổi staging trước, production sau, qua MR).
