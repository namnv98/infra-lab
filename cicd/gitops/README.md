# demo-gitops

Trạng thái mong muốn của các service demo trên k3s. Argo CD theo dõi repo này; **không sửa cụm bằng tay**.

```
envs/<env>/<service>.yaml      values từng service / môi trường. Jenkins sửa dòng "tag:"
                                 staging    — commit thẳng sau mỗi build main
                                 production — MR "Promote …"; merge = deploy
argocd/                        AppProject + Application <service>-<env>: chart <service>@<version> từ Nexus
                                 + values ở envs/ (Argo CD tự quản lý qua demo-root)
bootstrap/root.yaml            áp dụng 1 lần lên cụm
```

Cùng một host cho mỗi môi trường: `/` → demo-frontend, `/api` → demo-backend.
Chart của từng service nằm tập trung ở repo `helm-charts`, phát hành lên Nexus `helm-hosted`. Nâng chart: đổi `targetRevision` trong `argocd/<svc>-<env>.yaml` (staging trước).
Thêm service: thêm `envs/<env>/<svc>.yaml` và `argocd/<svc>-<env>.yaml`.
Rollback: revert commit tương ứng trong `envs/`.
