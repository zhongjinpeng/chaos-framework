# Docker 与 Kubernetes 云原生生产部署手册

本手册说明如何将基于 `chaos-framework` 构建的微服务、网关与授权中心以云原生最佳实践部署到生产 Kubernetes 集群。仓库根目录下 `deploy/k8s/` 已提供完整可落地的参考清单。

---

## 1. 容器镜像分层构建与安全基线

所有脚手架（`chaos-archetype-*`、`chaos create project`）与示例服务均采用 **Spring Boot 3.5 JarTools 分层多阶段构建**：

1. **四层缓存分离**：依次复制 `dependencies/`、`spring-boot-loader/`、`snapshot-dependencies/`、`application/`，日常业务代码变更仅重传最顶层几百 KB 的 `application` 层，镜像构建与节点拉取提速 80% 以上。
2. **最小权限非 Root 运行**：固定创建 UID/GID `10001` 的 `chaos` 用户运行进程，配合 Kubernetes `runAsNonRoot: true`、`readOnlyRootFilesystem: true`（挂载内存型 `/tmp` `emptyDir`）与 `capabilities.drop: ["ALL"]` 满足 Pod Security Standards `restricted` 级别。
3. **Java 21 容器化 JVM 参数基线**：
   ```text
   -XX:MaxRAMPercentage=75.0 -XX:+UseZGC -XX:+ZGenerational -XX:+ExitOnOutOfMemoryError
   ```
   使用 JDK 21 分代 ZGC 将 GC STW 停顿控制在亚毫秒级，同时预留 25% 容器内存给 Metaspace、线程栈、Netty Direct Memory 与操作系统页缓存。

---

## 2. Kubernetes 部署架构与三态健康探针

仓库 `deploy/k8s/` 清单组成如下：

| 清单文件 | 职责说明 |
| --- | --- |
| `namespace.yaml` | 创建 `chaos-system` 命名空间（启用 `restricted` Pod 安全标准）与 `ResourceQuota` |
| `configmap.yaml` | 统一管理 `SPRING_PROFILES_ACTIVE=prod`、Nacos、Redis、MySQL、Kafka 连接地址 |
| `secret.yaml` | 统一管理数据库密码、Redis 密码与 OAuth2 客户端密钥（生产建议对接 ExternalSecrets / Vault） |
| `auth-server.yaml` | `example-auth-server` Deployment + Service + HPA + PodDisruptionBudget |
| `order-service.yaml` | `example-order-service` Deployment + Service + HPA + PodDisruptionBudget |
| `gateway.yaml` | `example-gateway` Deployment + Service + HPA + PodDisruptionBudget |
| `ingress.yaml` | 外部 TLS 终止、请求体大小限制与域名路由 |
| `servicemonitor.yaml` | Prometheus Operator 自动发现并抓取 `/actuator/prometheus` |

### 2.1 三态探针分离策略（防雪崩重启）
- **`startupProbe`**（`/actuator/health/liveness`，最长容忍 120s）：保护冷启动与数据库迁移阶段不被过早杀死。
- **`readinessProbe`**（`/actuator/health/readiness`）：未就绪或优雅停机期间自动从 Service Endpoint 摘除流量，但**不重启容器**。
- **`livenessProbe`**（`/actuator/health/liveness`）：仅检测进程自身存活，**严禁将外部 Redis / 下游依赖健康检查绑入 liveness**，避免中间件瞬时抖动引发全集群连环重启。

### 2.2 零损滚动发布与优雅停机（Graceful Shutdown）
1. 容器配置 `lifecycle.preStop: ["sh", "-c", "sleep 5"]`，确保 kube-proxy / Ingress Controller 完成 Endpoint 摘除后再向 Spring Boot 发送 `SIGTERM`；
2. 应用配置 `server.shutdown: graceful` 与 `spring.lifecycle.timeout-per-shutdown-phase: 30s`，排空在途 HTTP 请求、MQ 消费批次与异步审计队列；
3. 每个核心服务均配套 `PodDisruptionBudget (minAvailable: 1)` 与反亲和性 `podAntiAffinity`，节点维护驱逐时保持业务连续可用。

---

## 3. 手工部署

首次部署先创建 Secret（生产环境用 ExternalSecrets / Vault / SealedSecrets 注入真实值，不要直接应用仓库里的占位文件）：

```bash
kubectl apply -f deploy/k8s/namespace.yaml
kubectl apply -f deploy/k8s/secret.yaml      # 仅限本地或测试集群
```

之后的发布使用 `scripts/deploy-k8s.sh`，它应用清单（跳过 `secret.yaml`）、把三个 Deployment 切到指定镜像并等待滚动完成；
任一服务未在 `ROLLOUT_TIMEOUT`（默认 300s）内就绪时，全部回滚到上一个版本并以非 0 退出：

```bash
IMAGE_REGISTRY=ghcr.io/acme scripts/deploy-k8s.sh deploy 1.0.0
scripts/deploy-k8s.sh rollback
```

集群装有 Prometheus Operator（存在 `ServiceMonitor` CRD）时脚本会同时应用 `servicemonitor.yaml`。

## 4. CI/CD 发布流水线

`.github/workflows/release.yml`：

| 触发 | 行为 |
| --- | --- |
| 推送 `v*` 标签 | 打包三个示例服务，构建镜像推送到 `ghcr.io/<owner>/chaos-example-*:<版本>`（另打 `sha-<短提交>`），部署到 `staging` |
| 手动触发，`action=deploy` | 同上，可选 `production` 与镜像 tag |
| 手动触发，`action=rollback` | 不构建，直接 `kubectl rollout undo` 回滚到上一个版本 |

部署步骤调用同一个 `scripts/deploy-k8s.sh`，失败自动回滚。前置配置：

1. 仓库 Settings → Environments 创建 `staging`、`production`，`production` 配置人工审批（Required reviewers）。
2. 每个环境添加 Secret `KUBE_CONFIG`（kubeconfig 的 base64）。
3. 集群内的 `chaos-platform-secrets` 单独管理，流水线不会覆盖。

测试不在发布流水线中重复执行：合并到主干前由 [CI](testing-and-ci.md#2-ci-流水线) 完成。业务项目复制
`release.yml` 与 `deploy-k8s.sh` 后，替换其中的服务清单（模块目录、镜像名、Deployment 与容器名）即可。
