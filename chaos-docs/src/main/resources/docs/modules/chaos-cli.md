# chaos-cli

## 职责

面向开发团队的平台命令行工具（包装脚本 `scripts/chaos`，可软链为 `framework`）。只依赖 `chaos-codegen`，不进入运行时依赖。

| 子命令 | 说明 |
| --- | --- |
| `chaos create project\|service\|module <name>` | 按 **11 套模板**（`monolith`、`microservice`、`gateway`、`auth-server`、`api-service`、`reactive-service`、`job-worker`、`mq-consumer`、`ddd`、`layered`、`multi-tenant`）创建工程或子模块（`create module` 自动继承并挂载到父聚合 POM，生产配置默认采用 JWT + Redis 黑名单体制），框架版本在构建时自动注入 |
| `chaos generate <entity\|dto\|vo\|mapper\|service\|controller\|crud\|api\|test>` | 调用 `chaos-codegen`，从 SQL DDL（`--sql`）或 JDBC（`--jdbc-url`）生成 DDD/LAYERED 代码与单测（自动识别敏感/加密/字典列并保留 `custom-imports` 等保护区），支持 `--dry-run`、`--diff`、`--overwrite` |
| `chaos generate docker\|k8s` | 生成多阶段分层 `Dockerfile`，或包含 `Deployment` / `Service` / `HPA` / `PDB`（拆分内部管理端口 `9090`）的 Kubernetes 清单 |
| `chaos doctor` | 检查 parent / BOM、禁止直接依赖 `chaos-autoconfigure`、`chaos-test-support` scope、BOM 冗余 `<version>`、`package-info.java`、`spring.factories`、生产配置危险开关/占位摘要/localhost 地址，以及开发规范中的接口路径、请求方式、GET 参数个数、SQL 位置与 Spring JDBC 使用 |
| `chaos version` | 输出 CLI 所属框架版本 |

完整用法见 [Chaos CLI 命令行工具使用手册](../guides/cli-guide.md)。
