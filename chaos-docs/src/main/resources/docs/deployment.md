# Docker 与 Kubernetes 云原生生产部署手册

本手册说明如何将基于 `chaos-framework` 构建的微服务、网关与授权中心以云原生最佳实践部署到生产 Kubernetes 集群。仓库根目录下 `deploy/k8s/` 与 `deploy/observability/` 已提供完整可落地的参考清单。

---

## 1. 容器镜像分层构建与安全基线

所有脚手架（`chaos-archetype-*`、`chaos create project` 11 套工程模板）与示例服务均采用 **Spring Boot JarTools 分层多阶段构建**：

1. **四层缓存分离**：依次复制 `dependencies/`、`spring-boot-loader/`、`snapshot-dependencies/`、`application/`，日常业务代码变更仅重传最顶层几百 KB 的 `application` 层，镜像构建与节点拉取提速 80% 以上。
2. **最小权限非 Root 运行**：固定创建 UID/GID `10001` 的 `chaos` 用户运行进程，配合 Kubernetes `runAsNonRoot: true`、`readOnlyRootFilesystem: true`（挂载内存型 `/tmp` `emptyDir`）与 `capabilities.drop: ["ALL"]` 满足 Pod Security Standards `restricted` 级别。
3. **Java 21 容器化 JVM 参数基线**：
   ```text
   -XX:MaxRAMPercentage=75.0 -XX:+UseZGC -XX:+ZGenerational -XX:+ExitOnOutOfMemoryError
   ```
   使用 JDK 21 分代 ZGC 将 GC STW 停顿控制在亚毫秒级，同时预留 25% 容器内存给 Metaspace、线程栈、Netty Direct Memory 与操作系统页缓存。

---

## 2. Kubernetes 部署架构、独立管理端口与三态健康探针

仓库 `deploy/k8s/` 清单覆盖全部 **5 个核心示例服务**及网络安全基线：

| 清单文件 | 职责说明 |
| --- | --- |
| `namespace.yaml` | 创建 `chaos-system` 命名空间（启用 `restricted` Pod 安全标准）与 `ResourceQuota` |
| `configmap.yaml` | 统一管理 `SPRING_PROFILES_ACTIVE=prod`、`MANAGEMENT_SERVER_PORT=9090`、Nacos、Redis、MySQL、Kafka 连接地址 |
| `secret.yaml` | 按服务拆分的 5 个 Secret（`chaos-auth-server-secrets`、`chaos-gateway-secrets`、`chaos-order-service-secrets`、`chaos-mall-service-secrets`、`chaos-crm-service-secrets`），每个只含该服务读取的键：网关拿不到数据库密码与 JWK 加密密钥，业务服务拿不到 OAuth2 客户端口令。全部是占位值，原样应用后服务不可用（生产必须对接 ExternalSecrets / Vault） |
| `auth-server.yaml` | `example-auth-server`（业务端口 `9000` / 内部管理端口 `9090`）Deployment + Service + HPA + PDB |
| `gateway.yaml` | `example-gateway`（业务端口 `8080` / 内部管理端口 `9090`）Deployment + Service + HPA + PDB |
| `order-service.yaml` | `example-order-service`（业务端口 `8081` / 内部管理端口 `9090`）Deployment + Service + HPA + PDB |
| `mall-service.yaml` | `example-mall-service`（业务端口 `8082` / 内部管理端口 `9090`）Deployment + Service + HPA + PDB |
| `crm-service.yaml` | `example-crm-service`（业务端口 `8083` / 内部管理端口 `9090`）Deployment + Service + HPA + PDB |
| `ingress.yaml` | 外部 TLS 终止、请求体大小限制与域名路由（**仅转发网关业务端口 `8080`，绝不暴露 `9090` 管理端口**） |
| `networkpolicy.yaml` | 零信任东西向隔离：业务微服务仅允许网关与授权访问，各 Pod 内部管理端口 `9090` 仅允许 Kubelet 探针与监控命名空间 Prometheus 抓取 |
| `servicemonitor.yaml` | Prometheus Operator 自动发现并面向各服务内部管理端口（`9090`）抓取 `/actuator/prometheus` |

### 2.1 拆分独立内部管理端口（`management.server.port: 9090`）

生产环境统一采用**业务流量端口与内部管理端口物理隔离**架构：

```yaml
server:
  port: ${SERVER_PORT:8081}
management:
  server:
    port: ${MANAGEMENT_SERVER_PORT:9090}
  endpoints:
    web:
      exposure:
        include: health,info,prometheus
```

- **外部业务端口（如 `8080` / `9000` / `8081`）**：安全过滤链默认仅放行 `/actuator/health/**`，不暴露 `/actuator/prometheus`、环境明细或任何 `chaos*` 运维端点；外部 Ingress 只指向网关业务端口 `8080`。
- **内部管理端口（`9090`）**：承载 K8s `startupProbe` / `readinessProbe` / `livenessProbe`、Prometheus `/actuator/prometheus` 指标采集以及按需临时开启的 `chaos*` Actuator 运维端点，并由 `networkpolicy.yaml` 严格限制来源网段。
- **指标抓取必须放行**：Spring Security 对 Servlet 应用的管理端口同样生效。业务服务在 `chaos.security.permit-all`、授权服务器在 `chaos.authorization.permit-all-paths` 中加入 `/actuator/prometheus`（生产模板已包含），否则 Prometheus 抓取返回 401 / 403。端口拆分后业务端口上没有该地址；**不拆分端口时不要放行**。访问范围由 `networkpolicy.yaml` 限制。

### 2.2 三态探针分离策略（防雪崩重启）
- **`startupProbe`**（管理端口 `9090` `/actuator/health/liveness`，最长容忍 120s）：保护冷启动与数据库迁移阶段不被过早杀死。
- **`readinessProbe`**（管理端口 `9090` `/actuator/health/readiness`）：未就绪或优雅停机期间自动从 Service Endpoint 摘除流量，但**不重启容器**。
- **`livenessProbe`**（管理端口 `9090` `/actuator/health/liveness`）：仅检测进程自身存活，**严禁将外部 Redis / 下游依赖健康检查绑入 liveness**，避免中间件瞬时抖动引发全集群连环重启。

### 2.3 零损滚动发布与优雅停机（Graceful Shutdown）
1. 容器配置 `lifecycle.preStop: ["sh", "-c", "sleep 5"]`，确保 kube-proxy / Ingress Controller 完成 Endpoint 摘除后再向 Spring Boot 发送 `SIGTERM`；
2. 应用配置 `server.shutdown: graceful` 与 `spring.lifecycle.timeout-per-shutdown-phase: 30s`，排空在途 HTTP 请求、SSE 连接、MQ 消费批次与异步审计队列；
3. 每个核心服务均配套 `PodDisruptionBudget (minAvailable: 1)` 与反亲和性 `podAntiAffinity`，节点维护驱逐时保持业务连续可用。

---

## 3. 手工部署与滚动脚本

首次部署先创建命名空间与 Secret（生产环境用 ExternalSecrets / Vault / SealedSecrets 注入真实值，不要直接应用仓库里的占位文件）：

```bash
kubectl apply -f deploy/k8s/namespace.yaml
kubectl apply -f deploy/k8s/secret.yaml      # 仅限本地或测试集群
```

之后的发布统一使用 `scripts/deploy-k8s.sh`，它依次应用 `namespace`、`configmap`、`auth-server`、`order-service`、`mall-service`、`crm-service`、`gateway`、`ingress`、`networkpolicy`（自动跳过占位 `secret.yaml`），把 **5 个 Deployment** 切到指定镜像并逐一等待滚动完成；任一步骤失败（包括 `kubectl apply` 失败）或任一服务未在 `ROLLOUT_TIMEOUT`（默认 300s）内就绪时，自动恢复到部署前的版本并以非 0 退出。部署开始前脚本把各 Deployment 的 revision 和 `chaos-common-config` 内容记录到集群内的 ConfigMap `chaos-deploy-rollback`（回滚点）；回滚只对 revision 发生变化的 Deployment 执行 `rollout undo --to-revision=<部署前 revision>` 并恢复 ConfigMap，完成后清除回滚点，重复执行 `rollback` 不会把服务又切回去：

```bash
IMAGE_REGISTRY=ghcr.io/acme scripts/deploy-k8s.sh deploy 4.4.0
scripts/deploy-k8s.sh rollback
```

集群装有 Prometheus Operator（存在 `ServiceMonitor` CRD）时脚本会同时应用 `servicemonitor.yaml`；Grafana 看板与 Prometheus 告警规则导入方式见 [治理指标与健康检查](capabilities/metrics.md)。

## 4. CI/CD 发布流水线

`.github/workflows/release.yml`：

| 触发 | 行为 |
| --- | --- |
| 推送 `v*` 标签（需仓库变量 `AUTO_DEPLOY=true`，默认不执行） | 打包全部 **5 个示例服务**，构建多阶段分层镜像推送到 `ghcr.io/<owner>/chaos-example-*:<版本>`（另打 `sha-<短提交>`），部署到 `staging` |
| 手动触发，`action=deploy` | 同上，可选 `production` 与镜像 tag |
| 手动触发，`action=rollback` | 不构建，直接调用 `scripts/deploy-k8s.sh rollback` 回到最近一次 deploy 之前的版本（Deployment + ConfigMap） |

发布与回滚只允许从 `main` 分支或 `v*` 标签触发（`ref-guard` 作业校验），其它分支手动触发会直接失败。

前置配置：

1. 仓库 Settings → Environments 创建 `staging`、`production`，`production` 配置人工审批（Required reviewers）。
2. 每个环境添加 Secret `KUBE_CONFIG`（kubeconfig 的 base64）。
3. 集群内各服务的 Secret（`chaos-<服务>-secrets`，见 `deploy/k8s/secret.yaml`）单独管理，流水线不会覆盖；缺少任何一个时 `scripts/deploy-k8s.sh` 在变更前直接失败。

测试不在发布流水线中重复执行：合并到主干前由 [CI](testing-and-ci.md#2-ci-流水线) 完成。业务项目复制 `release.yml` 与 `deploy-k8s.sh` 后，替换其中的服务清单（模块目录、镜像名、Deployment 与容器名）即可。
