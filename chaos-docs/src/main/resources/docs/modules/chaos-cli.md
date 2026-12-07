# chaos-cli

## 职责

面向开发团队的平台命令行工具（包装脚本 `scripts/chaos`，可软链为 `framework`）。只依赖 `chaos-codegen`，不进入运行时依赖。

| 子命令 | 说明 |
| --- | --- |
| `chaos create project\|service\|module <name>` | 按 10 套模板（`monolith`、`microservice`、`gateway`、`auth-server`、`api-service`、`job-worker`、`mq-consumer`、`ddd`、`layered`、`multi-tenant`）创建工程，框架版本在构建时注入 |
| `chaos generate <entity\|dto\|vo\|mapper\|service\|controller\|crud\|api>` | 调用 `chaos-codegen`，从 SQL DDL（`--sql`）或 JDBC（`--jdbc-url`）生成代码，支持 `--dry-run`、`--diff`、`--overwrite` |
| `chaos generate docker\|k8s` | 生成多阶段 `Dockerfile`，或包含 `Deployment` / `Service` / `HPA` / `PDB` 的 Kubernetes 清单 |
| `chaos doctor` | 检查 parent / BOM、`package-info.java`、`spring.factories`、生产配置危险开关，以及开发规范中的接口路径、请求方式、GET 参数个数与 SQL 位置 |
| `chaos version` | 输出 CLI 所属框架版本 |

完整用法见 [Chaos CLI 命令行工具使用手册](../guides/cli-guide.md)。
