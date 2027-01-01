# chaos-framework 优化路线

## 目标

持续把 `chaos-framework` 从通用脚手架演进为企业级微服务治理平台。所有优化必须保持模块边界清晰、starter 只做依赖聚合、autoconfigure 独立、业务代码不侵入 framework。

> **这份文档只记录“要做什么”和“做到什么程度算完成”。**
> 每一项具体改了哪些类、哪些配置，看仓库根目录的 `CHANGELOG.md`；
> 能力的用法与边界，看对应的能力文档或模块文档。

## 执行原则

- 优先补齐已经声明但尚未形成闭环的能力。
- 优先做可配置、可替换、可测试的基础能力。
- 每完成一项同步更新模块文档、架构测试和示例。
- 不引入巨型 common，不新增无边界 util。
- 不使用 `spring.factories`，只使用 Spring Boot 4 `AutoConfiguration.imports`。

## 未决事项

按影响面排序。完成后从本表删除，变更记录写入 `CHANGELOG.md`。

### 功能未闭环

| 事项 | 现状 |
| --- | --- |
| 示例覆盖 | 示例没有文件任务、通知、推送、盲索引、API 签名、两级缓存、对象存储、Excel、功能开关与响应式服务示例 |

### 运行时验证

| 事项 | 现状 |
| --- | --- |
| 发布流水线首次运行 | CI、CodeQL 与 dependency-review 已在 GitHub 上完整通过；`release.yml` 的镜像构建与部署尚未运行过，需要真实集群、`staging` 环境与 `KUBE_CONFIG` |
| 集成测试覆盖面 | Testcontainers `*IT` 已覆盖 MySQL（流程/Saga/审计/单号/多租户/数据变更与字段加密/JDBC Outbox）、PostgreSQL（流程引擎）、Redis（`chaos-redis` 锁/幂等/限流/单号/SSE、`chaos-security-redis` JWT 黑名单/动态策略/签名 Nonce/授权会话存储、`chaos-web-reactive` 响应式限流与幂等、`chaos-gateway` 网关限流与动态鉴权）、Kafka（端到端收发）与 MinIO（`chaos-storage` 对象存储）；RocketMQ 容器链路、阿里云 OSS 云端网关、Nacos 动态路由容器联调及真实主从复制延迟下的读写分离仍有待按需补充 |
| 示例链路冒烟 | `scripts/smoke-examples-jwt.sh` 需要 Redis，只在主干 push 时由 CI 运行 |
| 服务级性能 | 只有组件微基准（见 [chaos-benchmarks](modules/chaos-benchmarks.md)），没有接口吞吐、GC 与连接池压测 |
| 虚拟线程 | 已验证 `spring.threads.virtual.enabled=true` 下上下文传播；仍需在真实连接池与 Redisson 下观察 pin 线程表现 |

### 发布门禁

| 事项 | 现状 |
| --- | --- |
| API 兼容检查在 CI 中执行 | 首发版本 1.0.0 没有可比基线，从 1.0.1 起启用（把 `chaos.api.check.skip` 改为 `false`）；`chaos-release` profile 的 enforcer 校验基线不为空转且与当前版本同一主版本。但 CI 只跑到 `validate`/`package`，japicmp 绑定在 `verify`，且基线制品不在 Maven Central 时会被 `ignoreMissingOldVersion` 静默跳过：目前只有本地手工发布并运行 `scripts/verify-api-compatibility.sh` 才真正执行。需要发布流水线或在 CI 中准备基线制品 |
| 依赖漏洞扫描 | 移除 Dependabot 后，`dependency-review` 只检查 PR 增量，BOM 中已有依赖后来披露的 CVE 不会被发现；CycloneDX SBOM 已生成但未扫描。传递依赖的安全版本目前在 `chaos-dependencies` 中手工钉住 |

### 已实现但缺少真实环境验证

| 事项 | 现状 |
| --- | --- |
| 数据库与 Redis 实现的集成测试 | `PgVectorStoreIT`、`JdbcInbox*IT`、`RedisAuthorizationStoresIT`（两步验证）、`RedisAiStoresIT`（待确认调用）、`RedisInfrastructureIT`（延迟队列死信）已编写，需要在有 Docker 的环境运行一次 |
| 企业微信、钉钉、MCP | 只对模拟服务验证过接口交互，需要用真实企业应用与常用 AI 客户端联调 |

### 待业务确认后再做

RabbitMQ 适配、TCC / Seata 分布式事务、短信云服务商通道（框架已内置 `SmsSender` SPI 与 Redis 验证码存储，待选定具体云厂商 SDK）、WebSocket 双向通信。

### 已知设计边界

- 分布式定时任务（`com.chaos.service.job`）只做分布式锁互斥与上下文传播，没有分片、失败重试、执行记录与手动触发；需要完整调度台时接入 XXL-Job / PowerJob，并关闭 `chaos.job.scheduling-enabled`。
- 网关限流 `chaos.gateway.rate-limit.fail-open` 默认 `false`：Redis 不可用时被限流的接口返回 429；更看重可用性而设回 `true` 时，需在监控中对 `chaos.ratelimit.errors{outcome="fail-open"}` 告警（规则示例见 [chaos-gateway](modules/chaos-gateway.md)）。
- 熔断、舱壁与超时使用 `chaos-core` 自带的弹性内核，没有接入 Resilience4j。
- 开放 API 签名只在业务服务内校验，网关不校验（避免 nonce 被网关与服务重复消费）；网关把签名路径加入白名单直接转发。
- 异步导入导出任务在进程内执行，不跨实例调度、不自动重试；进程重启会中断任务。
- SSE 推送是“尽力而为”，不保证送达；读写分离只把只读事务路由到副本，副本不做健康检查。
