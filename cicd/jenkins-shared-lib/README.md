# jenkins-shared-lib (`cicd-lib`)

Jenkins Shared Library dùng chung cho các service. Trong Jenkins nó được khai báo là Global Pipeline Library tên `cicd-lib`, mặc định lấy nhánh `main`.

```groovy
@Library('cicd-lib') _                 // hoặc @Library('cicd-lib@v1') để khoá phiên bản bằng tag
goServicePipeline(name: 'demo-app', gitopsRepo: 'git@gitlab.com:namnv-group1/demo-gitops.git')
```

| Hàm | Việc |
|---|---|
| `goServicePipeline(...)` | pipeline đầy đủ: test, build, push, staging, MR production |
| `dockerBuild(image, tag, target?, buildArgs?, pull?)` | `docker build` |
| `dockerPush(image, tag, credentialsId)` | login + push + logout |
| `gitopsUpdate(env, mode: push\|mr, repo, tag)` | sửa `envs/<env>/values.yaml` trong repo GitOps (script: `resources/cicd/update-gitops.sh`) |

Muốn tự ghép pipeline riêng thì gọi từng hàm trong `script { }`.
