# Chaos 云原生部署与可观测资产（`deploy/`）

本目录提供面向生产环境的 Kubernetes 部署参考清单与 Prometheus / Grafana 可观测性开箱配置：

| 子目录 | 内容说明 |
| --- | --- |
| `deploy/k8s/` | 命名空间与配额（`namespace.yaml`）、共享配置（`configmap.yaml`）与按服务拆分的密钥占位（`secret.yaml`，每个服务一个 Secret，只含自己读取的键）、五大示例服务（`auth-server.yaml`、`gateway.yaml`、`order-service.yaml`、`mall-service.yaml`、`crm-service.yaml`）、外部路由（`ingress.yaml`）、网络隔离策略（`networkpolicy.yaml`）及指标抓取（`servicemonitor.yaml`） |
| `deploy/observability/` | 基于 `ChaosMeterNames` 构建的 Grafana 服务治理总览看板（`grafana/`）与 Prometheus 告警规则（`prometheus/`） |

## 生产管理端口与安全基线

- **独立内部管理端口（`9090`）**：各服务生产环境统一配置 `management.server.port: 9090`，K8s 三态探针（`startupProbe` / `readinessProbe` / `livenessProbe`）与 Prometheus `ServiceMonitor` 均仅访问容器内部 `9090` 管理端口，并由 `networkpolicy.yaml` 限制来源且严禁经外部 Ingress 暴露；主业务端口与授权中心默认仅开放 `/actuator/health/**`，不对外暴露 `/actuator/prometheus` 或运维端点。
- **零损滚动与自动回滚**：通过 `scripts/deploy-k8s.sh` 统一部署五大服务（自动跳过占位 `secret.yaml`），任一步骤失败（含 `kubectl apply`）或任一 Deployment 未在超时窗口内就绪时，自动把 revision 发生变化的 Deployment 回滚到部署前版本（回滚点记录在 ConfigMap `chaos-deploy-rollback`），公共 ConfigMap 一并恢复；ConfigMap 的内容摘要写入 Pod 模板注解 `chaos.io/config-checksum`，只改配置也会触发滚动。
- **配额**：`namespace.yaml` 的 ResourceQuota 按五个服务 HPA 上限之和加滚动发布余量计算；调整副本上限或资源规格时同步修改。

## 套用到自己的工程

这里的 ConfigMap / Secret 键名对应示例服务（`AUTH_ISSUER_URI`、`AUTH_JWK_SET_URI`、`OAUTH2_CLIENT_*`）。
archetype 与 `chaos create project` 生成的工程使用另一组键名，套用清单时需在 ConfigMap / Secret 中提供：

| 场景 | 需要的环境变量 |
| --- | --- |
| web-service / gateway | `CHAOS_AUTH_ISSUER_URI`、`CHAOS_INTROSPECTION_CLIENT_ID`、`CHAOS_INTROSPECTION_CLIENT_SECRET`、`REDIS_HOST`、`REDIS_PORT`、`REDIS_PASSWORD` |
| auth-server | `CHAOS_AUTH_ISSUER_URI`、`CHAOS_CLIENT_ID`、`CHAOS_CLIENT_SECRET`、`CHAOS_JWK_KEY_ID`、`CHAOS_JWK_PRIVATE_KEY_LOCATION`、`CHAOS_JWK_PUBLIC_KEY_LOCATION`、`REDIS_*` |

缺少任何一个，应用都会因为占位符无法解析而启动失败。

## 快速命令

```bash
# 首次初始化命名空间（生产 Secret 请由 ExternalSecrets / Vault 注入）
kubectl apply -f deploy/k8s/namespace.yaml

# 滚动部署五大示例服务并在失败时自动回滚
IMAGE_REGISTRY=ghcr.io/acme scripts/deploy-k8s.sh deploy 4.4.0

# 回到最近一次 deploy 之前的版本（只撤销该次改动过的 Deployment，并恢复 ConfigMap；回滚点用完即清除）
# 回滚未全部成功时回滚点标记为待完成，修复前 deploy 会拒绝执行，需先重新执行 rollback
scripts/deploy-k8s.sh rollback
```

## 详细文档

- [Docker 与 Kubernetes 云原生生产部署手册](../chaos-docs/src/main/resources/docs/deployment.md)
- [治理指标与健康检查](../chaos-docs/src/main/resources/docs/capabilities/metrics.md)
- [运行诊断与可选运维端点](../chaos-docs/src/main/resources/docs/diagnostics.md)
