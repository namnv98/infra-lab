# Argo CD (Ansible + Helm)

Cài Argo CD lên một cụm Kubernetes có sẵn (k3s, kubeadm…). Ansible SSH vào **một host quản trị cụm**, cài `helm` lên đó nếu chưa có, rồi chạy chart chính thức `argo/argo-cd` với values sinh từ biến.

| | Chọn bằng | Giá trị |
|---|---|---|
| **Nguồn cài** | `argocd_install_source` | **online**: host tải helm và chart, cụm kéo image từ quay.io / ecr-public · **offline**: helm và chart lấy từ `bundle/`, image kéo từ registry nội bộ (`argocd_image_registry`) |
| **Truy cập** | `argocd_nodeport` / `argocd_ingress_host` | NodePort HTTP (mặc định 32080) và/hoặc Ingress (TLS kết thúc ở ingress controller) |

## Bắt đầu

```bash
cp inventory.example.ini inventory.ini   # host control-plane, user SSH có sudo
./install.sh
```

Mở `http://<IP node>:32080`. Đăng nhập bằng `admin`, mật khẩu ở `credentials/argocd_admin_password` (tự sinh lần đầu).

## Thao tác thường gặp

| Việc | Làm |
|---|---|
| Đổi mật khẩu admin | Sửa `credentials/argocd_admin_password` → `./install.sh` |
| Bật Ingress | `argocd_ingress_host: argocd.example.com` (và `argocd_ingress_class` nếu không phải traefik) → `./install.sh`. Bỏ host thì ingress bị gỡ |
| Tắt NodePort | `argocd_nodeport: 0` |
| Chỉnh chart | `argocd_extra_values` (merge đè lên values sinh ra), ví dụ `{ server: { replicas: 2 } }` |
| Nâng Argo CD | Đổi `argocd_chart_version` → `./install.sh`. Offline: chạy lại `bundle.yml` trước |
| Cài offline | Máy có internet: `ansible-playbook bundle.yml`. Chép các image trong `bundle/images.txt` lên registry nội bộ, giữ nguyên đường dẫn (`quay.io/argoproj/argocd:X` thành `<registry>/argoproj/argocd:X`). Đặt `argocd_install_source: offline`, `argocd_image_registry: <registry>` → `./install.sh` |

## Luồng chạy (`argocd.yml` → `roles/argocd/tasks/main.yml`)

```
kiểm tra   1 host · kubeconfig có · kubectl gọi được API · (offline) bundle khớp version
helm       cài binary đúng argocd_helm_version nếu thiếu / khác (online: get.helm.sh có checksum; offline: bundle)
chart      values.yaml render vào /opt/argocd · (offline) chart .tgz từ bundle
NodePort   port đã bị service khác chiếm → dừng, báo tên service
release    helm upgrade --install --wait (chỉ "changed" khi chart / values đổi)
admin      đăng nhập thử; sai → bcrypt bằng `argocd account bcrypt` trong pod, patch argocd-secret
           xoá argocd-initial-admin-secret
kiểm tra   /healthz qua NodePort và/hoặc ingress
```

Mật khẩu không nằm trong values Helm: bcrypt có salt ngẫu nhiên nên values sẽ đổi ở mỗi lần chạy. Bộ cài chỉ đặt lại mật khẩu khi đăng nhập thử thất bại, nên chạy lại vẫn ra 0 changed.

## Cấu trúc

```
inventory.example.ini      mẫu inventory (inventory.ini thật: gitignore)
group_vars/all.yml         mọi biến: phần trên người dùng chỉnh, phần cuối đường dẫn / biến suy ra
argocd.yml / install.sh    playbook chính
bundle.yml                 tạo bundle offline: helm, chart, images.txt, manifest.json
roles/argocd/
  tasks/main.yml           helm → chart → kiểm tra NodePort → release → admin → kiểm tra
  templates/values.yaml.j2 values Helm (domain, server.insecure, dex tắt, service, ingress, registry)
credentials/, bundle/      sinh ra, gitignore
```

## Biến chính (`group_vars/all.yml`)

| Biến | Mặc định | |
|---|---|---|
| `argocd_install_source` | `online` | `online` / `offline` |
| `argocd_chart_version` | `10.14.0` | chart argo/argo-cd (Argo CD v3.6.1) |
| `argocd_helm_version` | `v3.21.4` | helm cài lên host |
| `argocd_kubeconfig` | `/etc/rancher/k3s/k3s.yaml` | kubeadm: `/etc/kubernetes/admin.conf` |
| `argocd_namespace` | `argocd` | |
| `argocd_nodeport` | `32080` | `0` = không mở NodePort |
| `argocd_ingress_host` / `_class` | rỗng / `traefik` | |
| `argocd_image_registry` | rỗng | registry nội bộ chứa bản sao image |
| `argocd_extra_values` | `{}` | values Helm thêm |

## Giới hạn

- Host trong `[argocd_k8s]` phải gọi được ClusterIP của service (đúng với node trong cụm). Bước đặt mật khẩu và kiểm tra đi qua ClusterIP.
- Dex (SSO) bị tắt. Muốn dùng thì bật qua `argocd_extra_values: { dex: { enabled: true } }` và cấu hình SSO.
- Bộ cài không tạo chứng chỉ TLS cho ingress. TLS do ingress controller hoặc cert-manager lo.
- Gỡ Argo CD: `helm -n argocd uninstall argocd`. CRD của Argo CD được giữ lại; xoá tay nếu cần.
