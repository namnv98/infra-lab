# demo-gitops

Trạng thái mong muốn của demo-app trên k3s. Argo CD theo dõi repo này; **không sửa cụm bằng tay**.

```
charts/demo-app/        Helm chart dùng chung
envs/staging/           values staging    — Jenkins commit thẳng tag mới sau mỗi build main
envs/production/        values production — Jenkins mở MR "Promote …"; merge = deploy production
argocd/                 AppProject + 2 Application (Argo CD tự quản lý qua demo-root)
bootstrap/root.yaml     áp dụng 1 lần lên cụm
```

Rollback: revert commit tương ứng trong `envs/<env>/values.yaml`.
