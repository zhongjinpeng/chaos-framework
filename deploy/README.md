# Chaos 云原生部署与可观测资产（`deploy/`）

本目录提供面向生产环境的 Kubernetes 部署参考清单与 Prometheus / Grafana 可观测性开箱配置：

| 子目录 | 内容说明 |
| --- | --- |
| `deploy/k8s/` | 命名空间与配额（`namespace.yaml`）、共享配置与密钥占位（`configmap.yaml`、`secret.yaml`）、五大示例服务（`auth-server.yaml`、`gateway.yaml`、`order-service.yaml`、`mall-service.yaml`、`crm-service.yaml`）、外部路由（`ingress.yaml`）、网络隔离策略（`networkpolicy.yaml`）及指标抓取（`servicemonitor.yaml`） |
| `deploy/observability/` | 基于 `ChaosMeterNames` 构建的 Grafana 服务治理总览看板（`grafana/`）与 Prometheus 告警规则（`prometheus/`） |

## 生产管理端口与安全基线

- **独立内部管理端口（`9090`）**：各服务生产环境统一配置 `management.server.port: 9090`，K8s 三态探针（`startupProbe` / `readinessProbe` / `livenessProbe`）与 Prometheus `ServiceMonitor` 均仅访问容器内部 `9090` 管理端口，并由 `networkpolicy.yaml` 限制来源且严禁经外部 Ingress 暴露；主业务端口与授权中心默认仅开放 `/actuator/health/**`，不对外暴露 `/actuator/prometheus` 或运维端点。
- **零损滚动与自动回滚**：通过 `scripts/deploy-k8s.sh` 统一部署五大服务（自动跳过占位 `secret.yaml`），任一 Deployment 未在超时窗口内就绪时自动回滚全部服务。

## 快速命令

```bash
# 首次初始化命名空间（生产 Secret 请由 ExternalSecrets / Vault 注入）
kubectl apply -f deploy/k8s/namespace.yaml

# 滚动部署五大示例服务并在失败时自动回滚
IMAGE_REGISTRY=ghcr.io/acme scripts/deploy-k8s.sh deploy 1.0.0

# 一键回滚全部服务到上一版本
scripts/deploy-k8s.sh rollback
```

## 详细文档

- [Docker 与 Kubernetes 云原生生产部署手册](../chaos-docs/src/main/resources/docs/deployment.md)
- [治理指标与健康检查](../chaos-docs/src/main/resources/docs/capabilities/metrics.md)
- [运行诊断与可选运维端点](../chaos-docs/src/main/resources/docs/diagnostics.md)
