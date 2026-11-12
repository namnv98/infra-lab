# Chuyển registry Harbor → Nexus — runbook (đã diễn tập trên lab 2026-11-12)

Lab: Harbor `10.50.16.2:8880` (project `apps`, robot `k8s-pull` / `ci-push`) → Nexus docker-hosted `10.50.16.3:8082`.
App diễn tập: namespace `drill`, `be-api` (demo-backend:0.3.0), `fe-client` (demo-frontend:c5012262) — `apps-harbor.yaml`.
Kết quả: chép 3/3 tag cùng digest; đổi image + pull secret; **tắt Harbor, xoá cache image trên node → pod kéo lại từ Nexus, chạy bình thường**.

## 0. Chuẩn bị (trước ngày chuyển)
- Nexus: repo `docker-hosted` (có cổng / HTTPS riêng), user **ghi** cho CI (vd `cicd`) và user **chỉ đọc** cho k8s (vd `k3s-pull`, role `docker-pull`).
- Đặt `forceBasicAuth=false` cho repo docker (khi quyền ẩn danh đã TẮT): client lấy token một lần thay vì gửi mật khẩu mỗi request.
- Node k8s + máy CI tin registry mới: HTTPS (CA) — hoặc lab HTTP: `insecure-registries` (Docker) / `registries.yaml` mirror `http://` (k3s).
- Kiểm kê chỗ đang dùng Harbor (chỉ đọc). **Lấy image từ `.spec`, không dùng `..image`** (nó gồm cả `status` → báo nhầm):
  ```bash
  kubectl get deploy,sts,ds,cronjob -A -o jsonpath='{range .items[*]}{.metadata.namespace}/{.metadata.name}{"  "}{.spec.template.spec.containers[*].image}{.spec.jobTemplate.spec.template.spec.containers[*].image}{"\n"}{end}' | grep <harbor-host>
  kubectl get secret -A --field-selector type=kubernetes.io/dockerconfigjson
  grep -rn <harbor-host> <repo-gitops> <repo-helm-values> <Jenkinsfile/shared-lib>
  ```

## 1. Chép image (chạy lại nhiều lần được)
`copy-harbor-to-nexus.sh` — mọi project/repo/tag qua Harbor API, `crane copy` giữ digest, bảng OK/FAIL, `DRY_RUN=1` để xem trước.
```bash
sudo env HARBOR=… HARBOR_USER=admin HARBOR_PASS=… NEXUS=… NEXUS_USER=cicd NEXUS_PASS=… \
  TOOL_USER=ci-read TOOL_PASS=… CRANE_IMAGE=<registry>/go-containerregistry/crane:v0.20.3 [INSECURE=--insecure] \
  bash copy-harbor-to-nexus.sh
```
Chép trước vài ngày (phần lớn dữ liệu), ngày chuyển chạy lại để lấy phần mới.

## 2. Đóng băng Harbor
Harbor → *Configuration → System Settings → Repository Read Only* (API `PUT /configurations {"read_only":true}`).
Chạy lại bước 1 lần cuối → phải `chưa khớp: 0`.

## 3. Đổi sang Nexus — từng môi trường dev → UAT → prod
1. Tạo pull secret Nexus ở mỗi namespace (hoặc gắn vào ServiceAccount `default`).
2. Đổi image `<harbor-host>/…` → `<nexus-host>/…` (cùng đường dẫn `<project>/<repo>:<tag>`) + `imagePullSecrets` — **sửa trong gitops / values** (Argo CD sẽ ghi đè nếu chỉ `kubectl patch`).
3. CI: đổi registry đẩy image + credential (Jenkins `cicdConfig.registry`, `registryCredentialsId`).
4. Kiểm tra: `kubectl get events | grep Pulled` thấy host Nexus; pod Ready.

## 4. Chứng minh không còn phụ thuộc Harbor
- `kubectl get … .spec…` (lệnh ở bước 0) không còn host Harbor.
- **Tắt Harbor** (`docker compose stop`), xoá cache image trên 1 node (`crictl rmi`) rồi xoá pod → pod phải kéo lại được.
  Lý do: containerd đã có cùng digest thì `imageID` vẫn hiện tên Harbor dù kéo từ Nexus — chỉ xoá cache mới chắc.
- Để Harbor tắt (không xoá) 2–4 tuần; sao lưu `data_volume` rồi mới gỡ.

## Quay lại (rollback)
Harbor còn dữ liệu và chỉ đang tắt / read-only: `docker compose up -d`, tắt read-only, revert commit gitops (image + pull secret) → Argo CD sync.

## Bài học từ diễn tập
| Gặp phải | Cách xử lý |
|---|---|
| Nexus khoá user sau **4 lần sai mật khẩu** (`AuthRateLimiterServiceImpl`, 429, ~30 s, lặp lại nếu client cứ thử) | kiểm tra mật khẩu trước bằng `curl -u user:pass <registry>/v2/` (200); xem `nexus.log` |
| File mật khẩu không có xuống dòng → nối nhiều secret qua stdin bị dính | luôn `head -1 f; echo` khi ghép |
| Image crane chạy user không phải root → không đọc được `config.json` 700 → kéo ẩn danh | `docker run -u 0` hoặc chown/chmod cho đúng user |
| Harbor không tự lên lại sau `systemctl restart docker` (container phụ thuộc `harbor-log`) | `cd /opt/harbor && docker compose up -d` (nên có systemd unit) |
| Docker CLI không quyền socket → login sai đường | chạy bằng user trong nhóm `docker` / `sudo` |
| `public.ecr.aws` không proxy được qua Nexus | mirror về Docker Hub + `rewrite: "^docker/library/(.*)": "library/$1"` |
