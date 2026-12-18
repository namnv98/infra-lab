# Kubernetes trong production — 10 (+1) câu hỏi

Ghi chú cá nhân, dựa trên ý tưởng của một bài Medium về "10 câu hỏi phỏng vấn Kubernetes phân biệt người thuộc lệnh với người đã vận hành production". Bài gốc đúng về tinh thần nhưng sai hoặc thiếu ở khá nhiều chi tiết kỹ thuật; ghi chú này viết lại từng câu cho đúng, đối chiếu với doc chính thống (kubernetes.io, bản v1.37), và gắn với lab `layered-infra`.

Mỗi câu đi theo thứ tự: **câu hỏi kiểm tra gì** → **trả lời đúng** (cơ chế) → **bài gốc sai/thiếu gì** → **lab** → **lệnh**.

Tinh thần chung: *production thinking* không phải nhớ lệnh, mà là biết **cái gì hỏng, vì sao hỏng, và hệ thống cư xử ra sao khi bị ép** — trước khi nó đánh thức bạn lúc 2 giờ sáng.

Liên quan: [Networking trong Kubernetes — từ dưới lên](k8s-networking-overview.md).

## Mục lục

- [0. `kubectl delete pod` — chuyện gì thực sự xảy ra?](#0-kubectl-delete-pod--chuyện-gì-thực-sự-xảy-ra)
- [1. Node hết memory thì sao?](#1-node-hết-memory-thì-sao)
- [2. Pod kẹt CrashLoopBackOff — bắt đầu từ đâu?](#2-pod-kẹt-crashloopbackoff--bắt-đầu-từ-đâu)
- [3. Drain một node an toàn](#3-drain-một-node-an-toàn)
- [4. Rolling update hoạt động thế nào, hỏng ở đâu?](#4-rolling-update-hoạt-động-thế-nào-hỏng-ở-đâu)
- [5. DaemonSet khác Deployment ở đâu?](#5-daemonset-khác-deployment-ở-đâu)
- [6. Networking hoạt động thế nào?](#6-networking-hoạt-động-thế-nào)
- [7. Service timeout chập chờn — debug thế nào?](#7-service-timeout-chập-chờn--debug-thế-nào)
- [8. Requests và limits — vì sao cần cả hai?](#8-requests-và-limits--vì-sao-cần-cả-hai)
- [9. Thiết kế high availability](#9-thiết-kế-high-availability)
- [10. Nâng cấp cluster production](#10-nâng-cấp-cluster-production)
- [Bảng tổng hợp: bài gốc nói gì, thực tế ra sao](#bảng-tổng-hợp-bài-gốc-nói-gì-thực-tế-ra-sao)

---

## 0. `kubectl delete pod` — chuyện gì thực sự xảy ra?

Câu mở đầu của bài gốc: một người đã xoá hàng nghìn pod nhưng không giải thích được vòng đời, grace period, chuỗi tín hiệu, hay kubelet làm gì với lệnh đó.

### Trả lời

```text
kubectl delete pod web-1
 │
 ├─ API server: KHÔNG xoá ngay. Ghi deletionTimestamp + deletionGracePeriodSeconds
 │  (mặc định terminationGracePeriodSeconds = 30s). Pod hiện "Terminating".
 │
 ├─ Song song, không đồng bộ:
 │   ├─ EndpointSlice controller: endpoint của pod → ready=false, terminating=true
 │   │   → kube-proxy / Cilium / Ingress, Gateway gỡ dần pod khỏi load balancing
 │   │
 │   └─ kubelet trên node thấy pod bị đánh dấu xoá:
 │       1. Chạy preStop hook (nếu có) — đồng hồ grace period ĐÃ chạy từ trước bước này
 │       2. Hook xong → runtime gửi SIGTERM (hoặc STOPSIGNAL của image) tới PID 1 mỗi container
 │       3. Chờ tới hết grace period (nếu preStop vẫn chạy khi hết hạn: được gia hạn 1 lần 2s)
 │       4. Còn process sống → SIGKILL
 │       5. Báo trạng thái cuối về API server
 │
 └─ API server xoá hẳn object pod. Controller (ReplicaSet…) đã tạo pod thay thế từ lúc pod cũ bị đánh dấu.
```

Những điểm hay sai:

- **Grace period bao gồm cả preStop.** `preStop: sleep 20` với grace 30s thì app chỉ còn ~10s để xử lý SIGTERM. Cần lâu hơn → tăng `terminationGracePeriodSeconds`.
- **SIGTERM chỉ tới PID 1.** App chạy dưới `sh -c "java …"` mà shell không chuyển tiếp tín hiệu → app không bao giờ thấy SIGTERM, bị SIGKILL sau 30s. Dùng dạng exec (`["java", …]`), hoặc init nhẹ (tini/dumb-init).
- **Gỡ endpoint và SIGTERM không có thứ tự đảm bảo.** Đây là lý do của lỗi 502/503 lúc rollout và lý do tồn tại của `preStop` sleep (hành động `sleep` có sẵn trong `lifecycle.preStop`, không cần `sleep` binary trong image).
- `kubectl delete --grace-period=0 --force` chỉ xoá object khỏi API **ngay**, không chờ kubelet xác nhận container đã chết — với StatefulSet có thể dẫn tới hai pod cùng danh tính chạy song song.

---

## 1. Node hết memory thì sao?

**Kiểm tra:** hiểu eviction, QoS, và sự khác nhau giữa *kubelet evict* và *kernel OOM kill*.

### Trả lời: có hai cơ chế, chạy ở hai tầng khác nhau

**a) Kubelet node-pressure eviction** — chủ động, trước khi hết hẳn:

- Kubelet theo dõi tín hiệu như `memory.available`, `nodefs.available`, `imagefs.available`, `pid.available`. Ngưỡng **hard mặc định** (Linux): `memory.available<100Mi`, `nodefs.available<10%`, `imagefs.available<15%`, `nodefs.inodesFree<5%`.
- Vượt ngưỡng → node có condition `MemoryPressure` và taint `node.kubernetes.io/memory-pressure:NoSchedule` → scheduler ngừng đặt pod mới (trừ pod tolerate, như DaemonSet).
- Kubelet thử thu hồi tài nguyên cấp node trước (với disk: dọn container chết, image không dùng), rồi mới evict pod.
- **Thứ tự evict** — theo doc, kubelet **không dùng QoS class** để xếp hạng mà dùng:
  1. Usage có vượt **requests** không,
  2. **Pod Priority**,
  3. Usage vượt requests **bao nhiêu**.

  Kết quả: BestEffort và Burstable đang dùng vượt requests bị evict trước (theo priority, rồi mức vượt); Guaranteed và Burstable dùng dưới requests bị evict sau cùng. BestEffort luôn "vượt requests" (requests = 0) nên thực tế thường đi đầu — nhưng đó là hệ quả, không phải luật QoS.
- **Hard threshold → grace period 0s**, pod bị giết ngay, không tôn trọng `terminationGracePeriodSeconds`. Soft threshold dùng `evictionMaxPodGracePeriod` (lấy giá trị nhỏ hơn).
- **Không tôn trọng PodDisruptionBudget.**

**b) Kernel OOM killer** — bị động, khi kubelet không kịp:

- Kubelet đặt `oom_score_adj` theo QoS: Guaranteed `-997`, BestEffort `1000`, Burstable `min(max(2, 1000 − 1000×memoryRequest/memoryCapacity), 999)`. Pod `system-node-critical` cũng được `-997`.
- Kernel cộng điểm theo % memory đang dùng với `oom_score_adj` rồi giết container điểm cao nhất. Ở đây QoS **có** tác dụng trực tiếp.

**c) Container vượt memory limit của chính nó** — không liên quan tới áp lực node: cgroup của container chạm limit → kernel OOM kill **trong container** → `Last State: Terminated, Reason: OOMKilled, Exit Code: 137` → kubelet restart theo `restartPolicy`. Pod không bị evict, chỉ container restart.

### Bài gốc sai/thiếu

- "BestEffort chết trước, rồi Burstable, rồi Guaranteed" là xấp xỉ; doc ghi rõ kubelet không xếp theo QoS, và **Priority** đứng trước mức vượt.
- Gợi ý PDB ở câu này dễ gây hiểu nhầm: **node-pressure eviction bỏ qua PDB**. PDB chỉ chặn eviction qua API (drain, autoscaler).
- Thiếu cách phòng: đặt `system-reserved` / `kube-reserved` để OS và kubelet không tranh memory với pod; đặt requests sát thực tế để scheduler không nhồi quá tải; alert sớm trên memory node trước khi chạm ngưỡng 100Mi.

> **Lab:** kubelet không cấu hình `evictionHard` / `systemReserved` → dùng mặc định. Pod `whoami` (requests memory 16Mi, limit 64Mi) là **Burstable**.

### Lệnh

```bash
kubectl describe node <node> | grep -A8 Conditions          # MemoryPressure / DiskPressure / PIDPressure
kubectl get pod -A --field-selector=status.phase=Failed      # pod bị evict: Status=Failed, Reason=Evicted
kubectl get pod <pod> -o jsonpath='{.status.qosClass}'
kubectl get --raw /api/v1/nodes/<node>/proxy/configz | jq .kubeletconfig.evictionHard
```

---

## 2. Pod kẹt CrashLoopBackOff — bắt đầu từ đâu?

**Kiểm tra:** có cây chẩn đoán hay chỉ liệt kê công cụ.

### Trước hết: CrashLoopBackOff nghĩa là gì

Container **đã khởi động được** và **thoát** (vì bất kỳ lý do gì), kubelet restart rồi lại thoát. Kubelet chờ theo backoff mũ **10s, 20s, 40s… tối đa 300s (5 phút)**; container chạy ổn 10 phút thì reset bộ đếm. "CrashLoopBackOff" là trạng thái *đang chờ backoff*, không phải nguyên nhân.

Vì vậy bước đầu tiên của bài gốc — "kiểm tra image có tồn tại và kéo được không" — **sai chỗ**: image không kéo được thì pod ở `ErrImagePull` / `ImagePullBackOff`, container chưa từng chạy.

### Cây chẩn đoán

**Bước 1 — đọc đúng trạng thái** (`kubectl get pod`, cột STATUS):

| Trạng thái | Nghĩa | Hướng xem |
|---|---|---|
| `ErrImagePull`, `ImagePullBackOff` | không kéo được image | tên/tag, registry, `imagePullSecrets`, mạng tới registry |
| `CreateContainerConfigError` | thiếu Secret/ConfigMap tham chiếu, hoặc vi phạm `runAsNonRoot` (image chạy root) | `kubectl describe pod` → Events |
| `Init:CrashLoopBackOff`, `Init:Error` | **init container** lỗi — container chính chưa chạy | `kubectl logs <pod> -c <init>` |
| `CrashLoopBackOff` | container chính chạy rồi thoát lặp lại | bước 2 |
| `Running` nhưng `RESTARTS` tăng | liveness probe giết container | Events: `Liveness probe failed` |

**Bước 2 — exit code của lần chạy trước** (`kubectl describe pod` → `Last State`):

| Exit code | Thường là |
|---|---|
| `0` | process kết thúc bình thường — nhưng Deployment dùng `restartPolicy: Always` nên vẫn bị restart (chạy một job trong Deployment, hoặc entrypoint chạy nền rồi thoát) |
| `1`, `2`… | lỗi của app: config sai, thiếu biến môi trường, không kết nối được dependency |
| `126` / `127` | lệnh không thực thi được / không tìm thấy (sai `command`, thiếu binary, sai kiến trúc CPU) |
| `137` | SIGKILL: `Reason: OOMKilled` → vượt memory limit; không có OOMKilled → thường do liveness probe hoặc bị giết sau grace period |
| `139` | segfault |
| `143` | SIGTERM — bị dừng (thường do liveness fail, hoặc chủ động tắt) |

**Bước 3 — log của lần chạy đã chết**: `kubectl logs <pod> --previous` (log hiện tại thường rỗng vì container vừa khởi động lại).

**Bước 4 — cái gì mới thay đổi**: image/tag mới, ConfigMap/Secret mới, dependency (database, DNS) có sống không, probe vừa sửa.

**Bước 5 — vào được bên trong dù container chết ngay**: `kubectl debug <pod> -it --copy-to=dbg --container=<c> -- sh` tạo bản sao pod với lệnh khác để xem filesystem/config.

> **Lab:** hai nguyên nhân đặc thù:
> - Namespace trong `psa_restricted_namespaces` (`default`, `demo`, `gateway`, `cert-manager`) bắt Pod Security `restricted` → image chạy root sẽ không được tạo (`CreateContainerConfigError` hoặc bị từ chối lúc admission).
> - `readOnlyRootFilesystem: true` (như `whoami`) → app cố ghi `/tmp`, cache… sẽ crash với exit code lỗi I/O; cần mount `emptyDir` cho đường dẫn ghi được.
> - Kyverno (`lab/policy: strict`) từ chối image không đến từ Harbor ngay lúc **admission** — pod không được tạo, không phải CrashLoop; xem event của ReplicaSet.

---

## 3. Drain một node an toàn

**Kiểm tra:** có nghĩ tới tính liên tục của ứng dụng khi thao tác hạ tầng không.

### Cơ chế

- `kubectl cordon` — chỉ đánh dấu node `unschedulable`, pod đang chạy giữ nguyên.
- `kubectl drain` = cordon + **evict** từng pod qua **Eviction API** (không phải `delete` thẳng):
  - API server kiểm tra **PodDisruptionBudget**: được phép → `200`, pod bị xoá như bình thường (có grace period); vi phạm PDB → `429 Too Many Requests`, drain **thử lại** cho tới khi được hoặc hết `--timeout`; nhiều PDB cùng chọn một pod → `500`.
  - Pod của DaemonSet không evict được (controller tạo lại ngay) → phải có `--ignore-daemonsets`.
  - Pod dùng `emptyDir` → cần `--delete-emptydir-data` (dữ liệu mất).
  - Pod không có controller quản lý → cần `--force` (và sẽ không ai tạo lại).
- Xong việc → `kubectl uncordon`.

### PodDisruptionBudget

```yaml
apiVersion: policy/v1
kind: PodDisruptionBudget
metadata: { name: api, namespace: shop }
spec:
  maxUnavailable: 1                 # hoặc minAvailable; ưu tiên maxUnavailable — tự đúng khi scale
  selector: { matchLabels: { app: api } }
  unhealthyPodEvictionPolicy: AlwaysAllow   # pod đang không healthy thì không cần bảo vệ
```

- PDB chỉ chặn **voluntary disruption qua Eviction API** (drain, autoscaler gỡ node). Không chặn node chết, OOM, node-pressure eviction, hay `kubectl delete pod`.
- PDB **chặn drain vĩnh viễn** nếu không bao giờ thoả: `minAvailable` = số replica, hoặc 1 replica với `minAvailable: 1`. Drain treo tới timeout → maintenance kẹt. Kiểm tra `ALLOWED DISRUPTIONS` trước khi drain.
- Mặc định (`IfHealthyBudget`) pod Running nhưng chưa healthy chỉ bị evict khi ứng dụng không đang bị gián đoạn → app đang lỗi có thể chặn drain; `AlwaysAllow` tránh việc này.

### Bài gốc sai/thiếu

Câu chuyện "3 replica trên 3 node, drain là mất cả 3 cùng lúc" không đúng như kể: drain **một** node chỉ evict pod **trên node đó**. Mất cả 3 cùng lúc chỉ xảy ra khi:

- **drain nhiều node song song**, hoặc
- 3 replica **không hề nằm trên 3 node** — không có `topologySpreadConstraints`/anti-affinity, scheduler có thể đặt cả 3 lên một node, và drain node đó là mất hết.

PDB giải quyết trường hợp đầu; spread constraint giải quyết trường hợp sau. Cần cả hai.

> **Lab:** `ops-upgrade-cluster.yml` drain **từng node một** (`serial: 1`) với `--ignore-daemonsets --delete-emptydir-data --timeout=300s`, chờ node Ready rồi mới sang node tiếp theo. `whoami` có 2 replica + spread mềm nhưng **chưa có PDB** — trên on-prem (2 worker) drain một worker vẫn còn pod ở worker kia; trên GCP (1 worker) drain là mất dịch vụ.

```bash
kubectl get pdb -A                                  # ALLOWED DISRUPTIONS = 0 → drain sẽ treo
kubectl drain <node> --ignore-daemonsets --delete-emptydir-data --timeout=300s
kubectl uncordon <node>
```

---

## 4. Rolling update hoạt động thế nào, hỏng ở đâu?

**Kiểm tra:** hiểu chiến lược deploy và các kiểu hỏng.

### Cơ chế

Deployment tạo **ReplicaSet mới**, tăng dần nó và giảm dần ReplicaSet cũ trong giới hạn:

- `maxSurge` (mặc định **25%**, làm tròn **lên**) — được vượt bao nhiêu pod so với `replicas`.
- `maxUnavailable` (mặc định **25%**, làm tròn **xuống**) — được thiếu bao nhiêu pod sẵn sàng. Hai giá trị không được cùng bằng 0.
- Ví dụ `replicas: 3` mặc định → surge 1 (25% của 3 = 0.75 → lên 1), unavailable 0 (→ xuống 0): luôn tạo pod mới trước, đợi nó **available** rồi mới xoá pod cũ.
- Pod "available" = Ready liên tục ít nhất `minReadySeconds` (mặc định 0 — vừa Ready là tính, kể cả khi vài giây sau nó chết).

Chiến lược khác: `Recreate` (xoá hết cũ rồi mới tạo mới — có downtime, dùng khi hai phiên bản không chạy song song được).

### Probe quyết định rollout

| Probe | Fail thì | Dùng cho |
|---|---|---|
| `readinessProbe` | gỡ pod khỏi EndpointSlice (không nhận traffic), **không restart**; chạy suốt đời container | "sẵn sàng phục vụ chưa" |
| `livenessProbe` | **restart container** | "process có bị treo cứng không" |
| `startupProbe` | restart; trong lúc nó chưa thành công thì liveness/readiness chưa chạy | app khởi động chậm |

### Các kiểu hỏng

- **Readiness không bao giờ pass** → pod mới không available → rollout dừng ở giữa. Sau `progressDeadlineSeconds` (mặc định **600s**) Deployment có condition `Progressing=False, reason: ProgressDeadlineExceeded` — **và Kubernetes không làm gì thêm**: không tự rollback. Phải `kubectl rollout undo` hoặc công cụ bên trên (Argo Rollouts, Flux…) xử lý.
- **Probe kiểm tra sai thứ** → rollout "thành công" trong khi app trả 500: readiness chỉ kiểm tra process sống chứ không kiểm tra app phục vụ được.
- **Liveness kiểm tra dependency** (database) → database chậm là mọi pod bị restart cùng lúc → sự cố lan rộng. Liveness chỉ nên kiểm tra bản thân process.
- **`maxUnavailable` cao** → mất tải tạm thời; `maxSurge` cao → cần thêm tài nguyên, pod mới có thể `Pending` vì không đủ chỗ.
- **Pod cũ bị tắt cứng** → 502 lúc rollout (xem câu 0: preStop + xử lý SIGTERM).
- **Không đổi gì trong pod template** (chỉ đổi ConfigMap) → không có rollout nào; cần `kubectl rollout restart` hoặc đưa hash của config vào annotation của template.

`revisionHistoryLimit` (mặc định 10) giữ ReplicaSet cũ để rollback; đặt 0 là mất khả năng rollback.

```bash
kubectl rollout status deploy/<d> --timeout=5m     # dùng trong CI: fail nếu không xong
kubectl rollout history deploy/<d>
kubectl rollout undo deploy/<d> [--to-revision=N]
kubectl get deploy <d> -o jsonpath='{.status.conditions}'
```

---

## 5. DaemonSet khác Deployment ở đâu?

**Kiểm tra:** nhận diện pattern workload.

| | Deployment | DaemonSet |
|---|---|---|
| Số pod | `replicas` do bạn đặt, scale được | một pod trên **mỗi node đủ điều kiện**; không có `replicas` — số pod = số node khớp |
| Đặt pod | scheduler chọn node | controller xác định node đích, gắn node affinity theo tên node, rồi scheduler mặc định đặt pod |
| Taint | phải tự khai tolerations | tự động có tolerations: `not-ready`, `unreachable` (NoExecute — không bị đuổi khi node có vấn đề), `disk-pressure`, `memory-pressure`, `pid-pressure`, `unschedulable` (NoSchedule)… |
| Update | `RollingUpdate` (25%/25%) hoặc `Recreate` | `RollingUpdate` (mặc định `maxUnavailable: 1`, `maxSurge: 0`) hoặc `OnDelete` |
| Drain | bị evict | bị bỏ qua (`--ignore-daemonsets`) |
| Dùng cho | ứng dụng | tác nhân hạ tầng trên từng node: CNI, log collector, node exporter, CSI node plugin |

Chi tiết production:

- Giới hạn tập node bằng `nodeSelector` / `nodeAffinity`; muốn chạy cả trên control plane (bị taint `node-role.kubernetes.io/control-plane:NoSchedule`) thì thêm toleration tương ứng.
- Agent quan trọng nên có `priorityClassName: system-node-critical` (hoặc PriorityClass cao) để không bị đẩy ra khi node chật, và được `oom_score_adj` thấp.
- Update DaemonSet = **mọi node** bị ảnh hưởng; với CNI, một bản lỗi là toàn bộ mạng cluster hỏng → `maxUnavailable: 1` và theo dõi từng node.

> **Lab:** các DaemonSet hạ tầng: `cilium` (agent), `cilium-envoy` (Envoy cho Gateway API), speaker của MetalLB — đều phải chạy trên mọi node.

---

## 6. Networking hoạt động thế nào?

Chi tiết đầy đủ ở [k8s-networking-overview.md](k8s-networking-overview.md). Tóm tắt các điểm bài gốc cần sửa:

- "kube-proxy lập trình iptables **hoặc IPVS**" — IPVS đã **deprecated từ v1.35** (tắt mặc định từ v1.40, gỡ ở v1.43); hướng chính thức là **nftables**, hoặc thay hẳn kube-proxy bằng eBPF (Cilium, như lab).
- "Ingress cần ingress controller" — đúng, nhưng Ingress API đã **đóng băng**; Kubernetes khuyến nghị **Gateway API**, và ingress-nginx đã ngừng bảo trì từ 3/2026.
- "Pod IP không route được từ ngoài nếu không cấu hình đặc biệt" — đúng với overlay (VXLAN, như lab); với native routing / BGP / VPC CNI thì pod IP **có thể** route được từ ngoài — khi đó NetworkPolicy và firewall càng quan trọng.
- Còn thiếu: Service chỉ là rule DNAT/eBPF chứ không phải proxy; kết nối dài dính một pod; `externalTrafficPolicy` và IP client; `ndots:5`; NetworkPolicy theo từng chiều và cần CNI thực thi; MTU của overlay.

---

## 7. Service timeout chập chờn — debug thế nào?

**Kiểm tra:** khả năng khoanh vùng khi chưa rõ nguyên nhân.

### Cây giả thuyết

Nguyên tắc: **đi vòng qua từng tầng** để biết lỗi ở tầng nào, thay vì đoán.

1. **Có phải một vài pod cụ thể?**
   - `kubectl get endpointslices -l kubernetes.io/service-name=<svc>` — endpoint nào Ready, có pod nào ra vào liên tục (readiness chập chờn)?
   - `RESTARTS`, OOMKilled, log lỗi theo từng pod; gọi **thẳng từng IP pod** để so sánh.
2. **Có phải mạng?**
   - Lỗi chỉ với payload lớn → MTU (overlay trừ 50 byte, ICMP bị chặn).
   - Timeout đúng ~5s ở bước phân giải tên → race conntrack của DNS UDP.
   - Chỉ khi tải cao → cạn port SNAT, bảng conntrack đầy.
   - Policy drop ngắt quãng → `hubble observe --verdict DROPPED`.
3. **Có phải app?**
   - Phân phối latency (p50 vs p99), loại request nào chậm, connection pool cạn, GC pause.
   - Tải lệch do kết nối dài (HTTP/2, gRPC) dính vào một pod.
4. **Có phải tranh tài nguyên?**
   - **CPU throttling**: container chạm CPU limit bị kernel tạm dừng trong mỗi chu kỳ CFS → latency tăng vọt dù CPU *trung bình* thấp. Xem metric `container_cpu_cfs_throttled_periods_total` / `…_periods_total`.
   - Node quá tải, noisy neighbor (pod không đặt requests).
5. **Có phải timeout ở giữa đường?** Proxy/Gateway có timeout riêng (Envoy mặc định 15s/route), client có timeout riêng — timeout ngắn nhất trên đường đi quyết định.

### Đi vòng qua Service để khoanh vùng

| Gọi tới | Đi qua | Lệnh |
|---|---|---|
| Domain public | DNS ngoài → LB → Gateway → Service → pod | `curl -v https://…` |
| Gateway từ trong cluster | Gateway → pod | `curl -H 'Host: …' http://<IP Gateway>` |
| Service | DNS trong cluster → Service LB → pod | `kubectl run -it --rm t --image=nicolaka/netshoot -- curl http://<svc>.<ns>` |
| IP pod trực tiếp | chỉ mạng pod | `… curl http://<podIP>:<port>` |
| Bên trong pod | không qua mạng | `kubectl exec <pod> -- curl localhost:<port>` |
| Từ máy admin tới pod | API server → kubelet, bỏ qua Service và NetworkPolicy | `kubectl port-forward pod/<pod> 8080:<port>` |

Bài gốc gợi ý `kubectl proxy` để "bỏ qua Service gọi thẳng pod": `kubectl proxy` mở proxy tới **API server**, gọi được pod qua đường `/api/v1/namespaces/<ns>/pods/<pod>:<port>/proxy/`, nhưng traffic đi qua API server nên không phản ánh đường mạng thật. `port-forward` hoặc pod netshoot gọi thẳng IP pod cho kết quả rõ hơn. Lưu ý cả `proxy` lẫn `port-forward` đều **không bị NetworkPolicy chặn** — đừng dùng chúng để kết luận "policy cho phép".

---

## 8. Requests và limits — vì sao cần cả hai?

**Kiểm tra:** hiểu scheduling và hành vi lúc chạy.

### Cơ chế

| | `requests` | `limits` |
|---|---|---|
| Scheduler | chỉ đặt pod lên node còn đủ **requests chưa cấp phát** (không nhìn usage thật) | không dùng |
| CPU lúc chạy | **trọng số** chia CPU khi tranh chấp (cgroup `cpu.weight`) — không tranh chấp thì dùng thoải mái | trần cứng: chạm là bị **throttle** (CFS quota) |
| Memory lúc chạy | cơ sở cho eviction (usage > requests → bị evict trước) và `oom_score_adj` | vượt là bị **OOM kill** (`OOMKilled`, exit 137) — thực thi phản ứng, chỉ khi kernel thấy áp lực memory |

**QoS class** suy ra từ requests/limits:

- **Guaranteed**: mọi container đặt cả CPU và memory, requests = limits.
- **BestEffort**: không container nào đặt bất kỳ request/limit CPU hay memory nào.
- **Burstable**: còn lại.

### Bài gốc sai/thiếu

- "Đặt limits mà không có requests là nguy hiểm" — **sai**: doc ghi rõ nếu chỉ đặt limit, Kubernetes **chép limit sang làm request** (khi không có LimitRange đặt mặc định khác). Thứ nguy hiểm thật là **không đặt requests** (BestEffort, scheduler nhồi quá tải, bị evict đầu tiên) và **requests thấp hơn nhiều so với usage thật** (node overcommit → eviction dây chuyền).
- CPU limit thấp gây throttling trông như "app chậm" — đúng; nhiều team chọn **không đặt CPU limit**, chỉ đặt CPU request đúng, để tận dụng CPU rảnh mà không bị throttle (đổi lại phải tin requests đã đủ bảo vệ).
- Memory: luôn đặt **memory limit** (memory không nén được, vượt là chết) và đặt request sát usage thật.
- JVM: JDK hiện đại đọc limit của cgroup, nhưng heap mặc định chỉ ~25% memory nhìn thấy (`MaxRAMPercentage`); đặt `-XX:MaxRAMPercentage` hợp lý, và nhớ JVM còn dùng memory ngoài heap (metaspace, thread stack, direct buffer) → limit phải lớn hơn heap.
- Thiếu: `LimitRange` (đặt mặc định/khống chế requests, limits theo namespace) và `ResourceQuota` (tổng mức dùng của namespace); `ephemeral-storage` cũng là tài nguyên có requests/limits và gây eviction khi đầy.

> **Lab:** `whoami` đặt `requests: {cpu: 10m, memory: 16Mi}`, `limits: {memory: 64Mi}` — **không có CPU limit**, có memory limit → Burstable. Đúng pattern ở trên.

```bash
kubectl top pod -A --sort-by=memory
kubectl describe node <node> | grep -A10 "Allocated resources"   # tổng requests/limits trên node
```

---

## 9. Thiết kế high availability

**Kiểm tra:** tư duy hệ thống, bắt đầu từ **miền lỗi** (failure domain).

### Tầng workload

- **Nhiều replica trải qua miền lỗi**: `topologySpreadConstraints` theo `kubernetes.io/hostname` và `topology.kubernetes.io/zone`. `whenUnsatisfiable: DoNotSchedule` là ràng buộc cứng (pod `Pending` nếu không trải được), `ScheduleAnyway` là mềm (ưu tiên trải nhưng vẫn chạy).
- **PDB** cho voluntary disruption (câu 3).
- **Probe đúng** (câu 4): readiness để không nhận traffic khi chưa sẵn sàng; **startupProbe** cho app khởi động chậm.
- **PriorityClass**: workload quan trọng không bị pod kém quan trọng chiếm chỗ hoặc đẩy ra.
- **Requests đúng** để không bị noisy neighbor (câu 8).
- **Tắt êm** (câu 0): preStop + xử lý SIGTERM.

Bài gốc nói "dùng readiness gates nếu khởi động chậm" — **nhầm**: khởi động chậm là việc của **startupProbe**. `readinessGates` dùng để thêm **điều kiện bên ngoài** vào readiness (ví dụ load balancer của cloud đã đăng ký pod), do một controller khác ghi vào `status.conditions`.

### Tầng control plane

- **etcd cần quorum**: 3 member chịu mất 1, 5 member chịu mất 2. Số chẵn không tăng khả năng chịu lỗi. Mất quorum → API server chỉ đọc được hoặc không trả lời; pod đang chạy **vẫn chạy**, nhưng không ai tạo lại pod chết, không scale được.
- Nhiều API server sau một VIP / load balancer.
- **Backup etcd** và đã thử restore.

### Tầng ứng dụng và vận hành

Kubernetes lo lỗi hạ tầng; app vẫn phải lo lỗi tạm thời: timeout ở mọi lời gọi, retry có backoff + jitter (và chỉ retry thao tác idempotent), circuit breaker, connection pool, giảm tính năng thay vì sập (graceful degradation). Và HA không chỉ là kiến trúc: monitoring, alert, runbook, thời gian phát hiện và phản ứng.

> **Lab:**
> - **on-prem:** 3 master (`k8s-master-01..03`, etcd chịu mất 1) sau VIP kube-vip, 2 worker; có backup etcd (`etcd_backup_dir`, giữ 7 bản).
> - **GCP:** 1 master + 1 worker — **không có HA** ở bất kỳ tầng nào (mất master là mất API, mất worker là mất mọi app, alias IP Gateway không failover).
> - `whoami`: 2 replica, spread mềm theo hostname, có readiness/liveness, chưa có PDB.

---

## 10. Nâng cấp cluster production

**Kiểm tra:** đã thực sự nâng cấp hay chỉ đọc về nó.

### Version skew policy (bản chính thức)

| Thành phần | So với kube-apiserver |
|---|---|
| kube-apiserver (HA) | các instance chênh nhau tối đa **1 minor** |
| kube-controller-manager, kube-scheduler | không mới hơn API server, cũ hơn tối đa 1 minor |
| **kubelet** | không mới hơn API server, **cũ hơn tối đa 3 minor** (kubelet < 1.25 chỉ 2) |
| kube-proxy | cùng quy tắc với kubelet |
| kubectl | ±1 minor |

Bài gốc ghi "control plane và node chỉ được lệch một minor" — **sai** với Kubernetes hiện tại: kubelet được cũ hơn tới **3 minor**. Nhờ vậy có thể nâng control plane nhiều lần trước khi phải nâng node (nhưng không nên để lệch lâu).

Thứ tự nâng: **kube-apiserver → controller-manager, scheduler → kubelet** (node) → kube-proxy. Với kubeadm: **không được nhảy minor** (1.36 → 1.38 phải qua 1.37). Kubernetes duy trì 3 minor gần nhất, mỗi minor ~1 năm bản vá.

### Quy trình

1. **Chuẩn bị**
   - Đọc release notes / changelog: API bị gỡ, thay đổi hành vi, feature gate.
   - Quét **API deprecated**: [deprecation guide](https://kubernetes.io/docs/reference/using-api/deprecation-guide/), metric `apiserver_requested_deprecated_apis` của API server (ai đang gọi API sắp bị gỡ), công cụ như `pluto` / `kubent` cho manifest và Helm chart.
   - Kiểm tra **tương thích add-on**: CNI (Cilium có ma trận tương thích phiên bản Kubernetes), CoreDNS, CSI, Gateway API CRD, operator, admission webhook.
   - Nâng thử ở cluster non-prod trước.
2. **Ngay trước khi nâng**: mọi node Ready, **snapshot etcd**, biết cách restore.
3. **Control plane**: node đầu `kubeadm upgrade plan` → `kubeadm upgrade apply vX.Y.Z`; các control plane còn lại `kubeadm upgrade node`.
4. **Từng node một** (control plane trước, worker sau): drain → nâng kubelet/kubectl (worker chạy thêm `kubeadm upgrade node`) → restart kubelet → chờ Ready → uncordon → theo dõi app rồi mới sang node tiếp.
5. **Sau khi nâng**: kiểm tra workload, add-on, cảnh báo deprecated; giữ gói ở trạng thái hold để `apt upgrade` không tự nâng.

Không có "rollback" thật sự của control plane sau khi đã nâng — đường lui là restore etcd + cài lại bản cũ, nên bước 1–2 mới là bảo hiểm.

> **Lab:** `ansible/ops-upgrade-cluster.yml` làm đúng quy trình trên: assert chỉ nâng và **tối đa 1 minor** mỗi lần, snapshot etcd (`etcd-backup.sh`) trước khi nâng, `kubeadm upgrade plan/apply` ở master đầu, `kubeadm upgrade node` ở master khác, rồi `serial: 1` từng node: drain → nâng gói → hold gói → restart kubelet → chờ Ready. Phiên bản đặt ở `group_vars/all/versions.yml` (`k8s_version: "1.37.1"`). Chưa có bước tự động quét API deprecated và kiểm tra tương thích Cilium — làm tay trước khi đổi `k8s_version` sang minor mới.

---

## Bảng tổng hợp: bài gốc nói gì, thực tế ra sao

| Câu | Bài gốc | Thực tế (doc chính thống) |
|---|---|---|
| 1 | Evict theo QoS: BestEffort → Burstable → Guaranteed | Kubelet **không** xếp theo QoS: usage > requests → Priority → mức vượt. QoS chỉ chi phối `oom_score_adj` của kernel OOM killer. |
| 1 | Nhắc PDB khi node hết memory | Node-pressure eviction **bỏ qua PDB** và grace period (hard threshold: 0s). |
| 2 | Bước đầu: kiểm tra image kéo được không | CrashLoopBackOff nghĩa là container **đã chạy**; image lỗi là `ImagePullBackOff`. Bắt đầu từ trạng thái + exit code + `logs --previous`. |
| 3 | Drain → 3 replica trên 3 node mất cùng lúc | Drain một node chỉ evict pod trên node đó; mất hết khi drain song song hoặc replica không được trải. |
| 4 | Rollout dừng khi readiness fail | Đúng, và sau `progressDeadlineSeconds` (600s) chỉ có condition `ProgressDeadlineExceeded` — **không tự rollback**. |
| 6 | kube-proxy dùng iptables hoặc IPVS | IPVS deprecated từ v1.35; nftables hoặc eBPF. Ingress đóng băng → Gateway API. |
| 7 | `kubectl proxy` để gọi thẳng pod | Đi qua API server; `port-forward` hoặc pod debug gọi IP pod rõ hơn; cả hai bỏ qua NetworkPolicy. |
| 8 | Limits không có requests là nguy hiểm | Limit không có request → request = limit. Nguy hiểm là **không có requests** hoặc requests thấp hơn thực tế. |
| 9 | Readiness gates cho app khởi động chậm | Khởi động chậm → **startupProbe**; readiness gates là điều kiện ngoài do controller khác ghi. |
| 10 | Control plane và node lệch tối đa 1 minor | kubelet được cũ hơn API server tới **3 minor**; kubeadm không cho nhảy minor khi nâng control plane. |

Nguồn đối chiếu chính: kubernetes.io/docs — Node-pressure Eviction, Pod Lifecycle, Container Lifecycle Hooks, Pod QoS Classes, Resource Management for Pods and Containers, API-initiated Eviction, Disruptions, Configure PDB, Safely Drain a Node, Deployments, DaemonSet, Perform a Rolling Update on a DaemonSet, Liveness/Readiness/Startup Probes, Topology Spread Constraints, Version Skew Policy, Upgrading kubeadm clusters, Deprecated API Migration Guide.
