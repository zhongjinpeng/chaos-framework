# Changelog

所有重要变更都记录在这里。版本格式遵循语义化版本：`MAJOR.MINOR.PATCH`。

## 未发布

### 安全与正确性修复（升级时请留意行为变化）

- **方法权限切面**：`@Permission` / `@RequireAccess` / `@DataScope` 改由 `SecurityAnnotationAdvisor` 按运行时 Bean 类匹配，类级注解对继承自未加注解父类的方法同样生效；`@Permission("")` 由放行改为拒绝。自动装配的 Bean 由 `permissionAspect` 等切面改为 `chaosPermissionAdvisor` / `chaosRequireAccessAdvisor` / `chaosDataScopeAdvisor`；业务侧自行声明切面 Bean 时自动让位。
- **网关租户**：已认证但 token 不含租户 claim 的请求（平台用户、client_credentials）携带租户请求头时返回 403；需要平台用户切换租户时开启 `chaos.gateway.tenant.allow-authenticated-tenant-selection=true`。
- **网关 JWT**：token 必须带 `exp`；生产环境未配置 `chaos.gateway.jwt.issuer-uri` 与 `audiences` 时按生产安全策略阻断启动（可用 `chaos.production-safety.*` 降级为告警）。网关 ABAC 决策移出 Netty 线程；路径歧义且存在访问规则时直接拒绝（不再因"没有命中规则"而放行）。
- **网关 OAuth2 客户端凭据注入**：新增 `chaos.gateway.oauth2-clients.<name>.allowed-grant-types`，默认 `password`、`refresh_token`、`authorization_code`、`sms_code`；`grant_type` 缺失、冲突或不在列表内返回 400，默认不再允许 `client_credentials`。
- **WebFlux 业务栈**：`X-Tenant-Id` / `X-User-Id` 仅在 `chaos.web.reactive.forwarding.trust-identity-headers=true` 且直连地址属于 `trusted-proxies` 时采信；限流按可信代理解析的客户端 IP 计数；幂等在响应状态码 ≥ 400 时释放占位，key 按租户与用户隔离，非法 key 返回 400。
- **幂等 SPI**：`IdempotentRepository` 新增 `acquire` / `release(key, ownerToken)`（带默认实现，旧实现无需修改）；内存与 Redisson 实现按持有者令牌"比较后删除"，HTTP 与 MQ 消费失败释放不再误删其他请求重新获取的占位。
- **雪花 ID**：新增 `chaos.mybatis.id-generator.node-allocation`（`AUTO` 默认 / `STATIC` / `REDIS`）、`lease-time`、`namespace`。未显式配置节点且存在 Redisson 时，自动通过 Redis 租约为每个实例分配唯一节点，租约失效后拒绝发号。
- **流程 JDBC 存储**：唯一索引改为 `(tenant_id, process_code, business_type, business_id, running_marker)`，同一业务对象可以多次走完流程。流程表结构同时有其他调整，已按 1.0.0 建表的库请对照 `db/chaos-process-schema-{h2,mysql,postgresql}.sql` 编写迁移脚本。
- **弹性执行器**：超时后舱壁许可随后台调用真正结束才归还；超时路径恢复全部已注册上下文；`Error` 不再被包装为运行时异常。
- **审计**：异步审计在业务事务中发布的 SUCCESS 事件延迟到提交后入队，回滚时不再留下成功记录。
- **其他加固**：服务委托路径前缀按路径段匹配并拒绝歧义路径；ABAC DENY 策略的 `NOT_EQ` / `NOT_IN` 条件在属性缺失时按拒绝处理；登录失败锁定同时按用户名维度计数（换租户参数不能绕过）；`PlatformTenantContext.requireOrganizationTenant` 在租户为空时抛出异常；租户 Servlet 过滤器排除路径按应用内路径匹配并拒绝歧义路径；对象存储白名单中的 `image/*` 等通配不再放行 SVG、HTML 等可执行内容。

### 全链路闭环补齐（P0 ~ P2）

- **全链路灰度路由闭环**：网关 `GrayTagFilter` 默认剥离非可信外部 `X-Gray-Tag` 并支持按租户/用户/路径/请求头规则打标；`RequestContext`、`TraceHeaders`、OpenFeign、`RestClient`、`WebClient`、MQ 与 Python `chaos-tracing` 全程透传灰度标签；新增 `ChaosLoadBalancerAutoConfiguration` + `GrayTagServiceInstanceListSupplier` 按 Nacos 实例元数据优先路由灰度节点并在无匹配时平滑回退基线节点。
- **跨服务认证、授权与多租户安全闭环**：自动装配 `ServiceTokenFeignInterceptor` 与 `ServiceRestClients`（含 `ApiResult` 自动拆包、分离 `feign`/`http-client` 弹性注册表与服务级规则），修复 `@Async` 线程丢失 Bearer 令牌及 `client_credentials` 令牌污染 `LoginUser` / 清空透传租户上下文问题，`ServiceTokenGuard` 支持 Opaque 模式；修复授权服务器兜底安全链跳过与 `/api/v1/auth/logout` 403 冲突，会话索引增加 `tenantId` 维度并提供主动强制下线 API 与 `chaosAuthSessions` 运维端点；`refresh_token` 支持重载最新用户权限、Redis 重放墓碑与家族撤销联动 JWT 黑名单；补齐 `store-type=jdbc` 多方言建表脚本与客户端幂等种子化、多租户短信验证码存储/发送 SPI、Redis 共享 JWK 热轮换及网关动态 Redis ABAC 策略源。
- **WebFlux 双栈、SSE 票据鉴权与幂等回放闭环**：`chaos-web-reactive` 新增响应式 JWT/Opaque 认证与黑名单撤销校验、全信号 SLF4J MDC 桥接、访问耗时日志、响应式租户校验、Redisson 限流/幂等桥接及 `@LoadBalanced WebClient` 透传与弹性治理；SSE 新增 `POST /api/push/tickets` + `?ticket=` 一次性短期票据兑换（支持 Redis 原子核销）、`Last-Event-ID` 补发、全局连接上限与网关长连接舱壁豁免；幂等响应回放支持异步 `CompletableFuture`/`DeferredResult`、有界流式旁路缓冲（防大文件导出 OOM）、多值响应头及可选请求体摘要。
- **多租户缓存、物理隔离数据源与字段加密闭环**：默认启用 `TenantAwareCacheKeyStrategy`，`TwoLevelCache` 补齐租户作用域隔离、Spring 事务 `afterCommit`/回滚同步、空值独立短 TTL 与自动 `@EnableCaching`；打通 `TenantIsolationMode`（`DATABASE` / `SCHEMA`）与 `ChaosDynamicRoutingDataSource` 连接级 Schema 切换及 `ChaosTenantLineHandler` 自动跳过；修复 PostgreSQL 数值列数据权限字面量并提供 `StandardDataScopeProvider`；新增 `@BlindIndex` 盲索引自动维护、`FieldReencryptionService` 冷数据分批重加密及 `DataChangeInterceptor` 敏感/加密字段掩码脱敏。
- **可靠消息、流程 Saga、审计与业务组件闭环**：修复 Outbox `PAYLOAD_TYPE` 强类型还原，补齐死信查询/重放/归档、`MQ_OUTBOX_DEAD_LETTER` Gauge、Kafka 自动可靠拦截器、领域事件一对多扇出与分层服务 `IntegrationEventPublisher`；Saga 持久化并还原多租户上下文、修复缺失定义队头阻塞并支持重试/结单/归档；流程超时扫描绑定租户上下文并支持自动取消/通过/转交；修复审计 `schema.table` 与 JSON 递归脱敏并补齐可选运维端点；补齐 `DistributedJobRunner` 多租户执行、`ExcelFileTaskHelper` 异步导入导出模板、`@ExcelColumn(dictType)` 字典映射、通知重试/站内推送渠道及特性开关动态删除清理。
- **脚手架、代码生成、示例与 K8s 交付闭环**：`chaos-codegen` 对齐 `LayeredArchitectureAssertions`（`model.dto`/`model.vo`）、补齐 PO 审计填充与 `@TableLogic` 及 DDD/LAYERED 完整分页 CRUD + `Mapper.xml`；`chaos-cli` 新增 `reactive-service` 模板、按场景精准生成 `prod` 配置并实现 `chaos create module` 与增强 `doctor` 体检；5 个示例工程全部补齐 `application-prod.yml`、网关路由与 K8s 清单，修正 Grafana 看板指标。

## 1.0.0 — 2026-11-23

> **首个对外发布版本（Initial Public Release）**
> 基于 Java 21、Spring Boot `3.5.16` 与 Spring Cloud `2025.0.3`，面向企业微服务与 API 网关场景提供开箱即用的 DDD 分层基座、安全合规治理、可观测链路与生产防御门禁。

### 一、模块化架构与 Starter 体系

- **67 个 Maven 模块（含聚合 POM）**：
  - `chaos-dependencies` 作为无 parent 的独立公共 BOM 与唯一版本来源，全部 POM 统一采用 `${revision}`（定义于 `.mvn/maven.config`）；`chaos-boot-parent` 作为推荐业务应用 parent 发布，仅携带应用编译/测试/repackage 约定。
  - 20 个高内聚运行时功能模块 + 1 个集中装配模块 `chaos-autoconfigure`（微适配器均以 `<optional>true</optional>` + `@ConditionalOnClass` 内聚至所属域核心模块）：
    - **基础与编排**：`chaos-foundation/`（`chaos-core`、`chaos-domain`）、`chaos-trace`（W3C Trace、MDC、OpenFeign 透传与 Micrometer 指标实现）、`chaos-service`（编程式事务与提交后副作用 `TransactionalSideEffects`、重试、领域事件、异步/虚拟线程上下文传播、分布式定时任务 `com.chaos.service.job.DistributedJobRunner`）。
    - **安全、租户与审计**：`chaos-security/`（`chaos-security-api` 无 Spring 安全契约、`chaos-security` Servlet 资源服务器、`chaos-authorization` OAuth2 授权服务器、`chaos-security-redis` 跨栈 Redis 黑名单与授权存储）、`chaos-tenant`、`chaos-audit`（结构化日志、有界异步发布与可选 JDBC 落库）。
    - **Web、网关与调用**：`chaos-web`（Servlet MVC）、`chaos-web-reactive`（WebFlux 响应式业务栈）、`chaos-gateway`（Spring Cloud Gateway 过滤器与可选 Nacos 动态路由）、`chaos-http-client`（`ServiceHttpClients`、OpenFeign 响应解包与熔断舱壁）。
    - **数据、流程、消息与存储**：`chaos-data/`（`chaos-mybatis`、`chaos-redis`）、`chaos-excel`（基于 Apache POI `5.5.1` 的导入导出，含文档安全校验）、`chaos-process`（状态机、流程引擎与 Saga，内存 / JDBC 存储）、`chaos-mq`（可靠消息 Outbox 与可选 JDBC/Kafka/RocketMQ 适配）、`chaos-storage`（对象存储端口、本地存储与可选 OSS/MinIO 适配）。
  - 全部 `@AutoConfiguration` 集中于单一 `chaos-autoconfigure`（`META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`），所有特征库与三方框架均声明为 `optional`。
- **双层 Starter 依赖入口（18 个纯 POM 聚合模块，零 Java 源码）**：
  - **场景 Starter**：`chaos-web-service-starter`（Servlet 业务服务一站式入口）、`chaos-gateway-starter`（WebFlux API 网关）、`chaos-authorization-starter`（OAuth2 授权服务器，内置 Actuator + Prometheus）。
  - **能力 Starter（15 个）**：`chaos-application-starter`（也可单独作为非 Web 后台 / 消费者 / 定时任务的入口）、`chaos-web-starter`、`chaos-security-starter`、`chaos-tenant-starter`、`chaos-audit-starter`、`chaos-observability-starter`、`chaos-cloud-starter`、`chaos-cloud-reactive-starter`、`chaos-cloud-nacos-starter`、`chaos-mybatis-starter`、`chaos-redis-starter`、`chaos-mq-starter`、`chaos-process-starter`、`chaos-storage-starter`、`chaos-excel-starter`。
- **脚手架、示例与测试支持**：
  - `chaos-archetypes/`：提供 `chaos-archetype-web-service`、`chaos-archetype-gateway`、`chaos-archetype-auth-server` 三套离线可验证的脚手架工程（`chaos-boot-parent` + DDD 分层 + 场景配置模板）。
  - `chaos-examples/`：`example-auth-server`、`example-gateway`、`example-order`（`order-api` + `order-server`，DDD）、`example-mall`（DDD，模块内 Facade / 领域事件协作 + Saga）、`example-crm`（传统分层）与本地联调 `docker-compose.yml`。
- **开发者工具（不进入运行时依赖）**：`chaos-cli`（`scripts/chaos`：10 套工程模板、代码生成、`doctor` 体检、Docker / K8s 清单）、`chaos-codegen`（DDL / JDBC 双输入、DDD / 分层双输出、生成清单防止覆盖手工代码）、`chaos-benchmarks`（核心热路径微基准，不发布）。
  - `chaos-test-support`（`test` scope 复用夹具）：`@WithChaosContext`、`ChaosMockMvcSecurity`、`InMemoryRedisTemplates`、`ChaosContainers`、`DddArchitectureAssertions`、`ProductionSafetyTestSupport`。
  - `chaos-python/chaos-tracing`：与框架版本对齐的 Python W3C Trace 中间件（ASGI / WSGI / gRPC），支持 `ruff`、`mypy --strict` 与 `pytest`。

### 二、核心能力与安全韧性

- **跨传输栈统一契约与 Web 防线**：
  - `chaos-core` 提供 `ApiResult` / `DefaultApiResult` / `ApiResultJson`，确保 Servlet、WebFlux 业务服务与 API 网关错误响应字段完全一致。
  - `chaos-web`（Servlet）提供统一 `Result` 包装、`GlobalExceptionHandler`、可信代理客户端 IP 与身份头防伪造（`ChaosHeaders` / `ForwardedClientIpResolver`）、LRU 限流、`@Idempotent` 三态幂等（含可选响应体回放）及中英文错误文案 `MessageSource`。
  - `chaos-web-reactive`（WebFlux）提供非阻塞 `ReactiveResultHandler`、`ReactiveGlobalExceptionHandler`、`ReactiveTraceWebFilter`（Reactor Context）、Redis/内存非阻塞限流与幂等及安全响应头（与网关栈存在时自动让位）。
- **原生故障隔离（CircuitBreaker / Bulkhead / Timeout Budget）**：
  - `chaos-core` 内置无外置重型依赖的 `SlidingWindowCircuitBreaker`、`SemaphoreBulkhead`、`ResilienceRegistry` 与 `ResilienceExecutor`。
  - 已分别通过 `GatewayResilienceFilter`（按路由隔离）和 `ChaosResilientFeignClient` / `ResilientHttpRequestInterceptor`（按目标服务隔离）保护跨服务通信，统一输出 `429`/`503` 与 `chaos.resilience.*` 指标。
- **全链路安全与多租户隔离**：
  - OAuth2 授权服务器支持扩展 `grant_type`（`password`、`sms_code`、`refresh_token` 重放检测）、登录失败锁定、JWK 密钥轮换、注销实时撤销与设备/客户端维度互踢索引。
  - 统一 RBAC + ABAC 策略模型（`chaos-security-api`）支撑网关粗粒度鉴权与下游 `@Permission`/`@RequireAccess` 细粒度及数据权限控制；网关与资源服务器共享同一 Redis JWT 撤销索引（`chaos-security-redis`）。
  - MyBatis-Plus 集成多租户 SQL 改写与数据权限拦截器，租户缺失与空数据权限条件默认采用 `DENY`（fail-closed）策略，并在 SQL 拼接层面严格转义与校验标识格式。
- **二级缓存、可靠消息与对象存储**：
  - `chaos-redis` 提供 Redisson 分布式锁、幂等仓储、限流、布隆过滤器、延迟队列，以及 Caffeine L1 + Redis L2 `TwoLevelCacheManager`、`CacheAsideTemplate`（支持空值防穿透、按 key 单飞防击穿与 Redis Pub/Sub 跨实例 L1 广播失效）。
  - `chaos-mq` 提供与业务同事务落库的 Outbox 写入（`OutboxPublisher`）、多实例防重抢占派发（`claimDueMessages` / `completeClaim`）、死信退避、定时清理与幂等消费还原。
  - `chaos-storage` 提供路径穿越校验、`max-object-size` 流式截断及 `1s ~ 7d` 预签名 TTL 校验。

- **业务通用能力**：
  - 开放 API 签名与防重放：`chaos-security-api` 的 `ApiSignatures` / `ApiSignatureVerifier`（HMAC-SHA256、时间窗口、nonce），资源服务器 `ApiSignatureFilter` 以 `LoginUser(app:<appKey>)` 身份进入业务代码，`RedisNonceStore` 多实例防重放。
  - 数据库字段加密：`chaos-mybatis` 的 `FieldEncryptor`（AES-256-GCM、keyId 轮换、HMAC 盲索引）与 `EncryptedStringTypeHandler`。
  - 读写分离：只读事务经 `LazyConnectionDataSourceProxy` 路由到副本（`chaos.mybatis.read-write`），其余访问走主库。
  - 字典与枚举翻译：`@Dict` 字段在响应 JSON 中追加 `<字段名>Label`，`DictEnum` 枚举字典、`DictionaryProvider` 扩展与 `GET /api/dicts/items`。
  - 功能开关与灰度：`FeatureFlags`（租户、用户、稳定分桶比例），规则来自 `chaos.feature.flags`，随配置刷新生效。
  - 异步导入导出：`chaos-service` 的 `FileTaskService`（有界线程池、上下文传播、结果入对象存储、仅提交人可见、重启中断标记）。
  - 消息通知：`NotificationService` 与邮件、签名 Webhook 渠道，短信等渠道实现 `NotificationChannel`。
  - 服务端推送：SSE `GET /api/push/connect` 与 `PushService`，多实例经 Redis Pub/Sub 转发（`RedisPushRelay`）。
- **审计与业务单号**：登录日志统一属性名（`AuditAttributeKeys`），新增审计查询 `JdbcAuditEventRepository`（按动作前缀区分登录日志与操作日志）与保留期分批清理（`chaos.audit.jdbc.retention`）；`@OperationLog` 记录业务操作（安全的 SpEL 描述模板、耗时、结果，业务拒绝记录提示、技术异常只记类型）；`@TrackChanges` 实体在操作日志范围内记录字段级变更（`DataChangeInterceptor`，修改前按主键读旧值、绕过一级缓存）；业务单号生成器 `BusinessNumberGenerator`（前缀 + 日期 + 流水，按租户、按周期重置，Redis INCR / JDBC 号段存储）。
- **状态机与流程引擎**：状态机拒绝改为业务异常（409 / 400）；流程引擎重写为 `DefaultProcessEngine` + `ProcessStore`（内存 / JDBC，移除 Redis 实现），支持排他网关条件、服务任务、会签 / 或签 / 比例签、转办、委派、撤回、取消、挂起、超时事件、待办 / 已办 / 我发起的查询与流转历史；流程事件在操作事务内发布并转发为 Spring 事件，业务回写与流程推进原子提交；`ProcessDefinition` Bean 启动时自动注册；示例 `example-crm` 增加积分发放审批流程。
- **消息消费与 Saga**：`ReliableMessageConsumerFactory` 按 `chaos.mq.consumer.*` 组装上下文还原 + 幂等消费，`KafkaMessageConsumerAdapter` / `RocketMqMessageConsumerAdapter` 与发布端头部约定一致；`SagaCoordinator` 支持 `SagaDefinition` + JDBC 状态存储（`chaos_saga_instance`）与崩溃恢复补偿。

### 三、可观测性、启动诊断与工程质量门禁

- **可观测性**：统一 W3C Trace 透传、`X-Trace-Id` 兼容、虚拟线程与 `TaskDecorator`/`ContextRegistry` 上下文传播，输出低基数框架治理指标（`ChaosMeterNames`，含两级缓存命中 `chaos.cache.gets` 与 Saga 指标）与 `/actuator/health` 中的 `chaosRuntime`、`chaosMqOutbox` 组件；`deploy/observability/` 提供 Grafana 服务总览看板与 Prometheus 告警规则，`docs/templates/addons/observability.yml` 提供 OTLP 导出配置。
- **启动诊断与生产安全防线**：
  - 启动时打印携带构建版本号的 Chaos Banner 与脱敏启动摘要报告，接入自定义 `ChaosDiagnosticRule` 排查 Nacos 命名空间、异步审计、代理网段、技术栈误混等常见风险。
  - 生产模式（`prod`/`production`/`prd` 或 `chaos.production-safety.production-mode=true`）下检测 `InMemory*`、`Noop*`、`localhost` issuer、`{noop}` secret 等开发默认实现时默认 `fail-fast` 阻断启动，并以统一“问题 / 原因 / 修复建议”的 `ChaosDiagnosticException` 暴露。
- **质量与发布治理**：
  - 架构守卫：`chaos-architecture-tests`（10 条 POM/源码依赖方向与分层边界测试）+ `ArchitectureRulesArchUnitTest`（ArchUnit `1.4.1` 字节码约束）+ `OptionalDependencyIsolationTest`（真实独立 JVM 移除模块校验无 `NoClassDefFoundError`）。
  - 覆盖率与文档门禁：全部 Java 代码模块在 `-Pchaos-coverage` 下强制满足 `70%` 指令 / `55%` 分支 JaCoCo 门槛；开启 Javadoc `doclint=all,-missing`；提供 `scripts/generate-configuration-reference.py`（从配置元数据自动生成并校验 351 项配置文档）。
  - 发布治理：`chaos-release` profile 集成 Maven Enforcer 依赖收敛、CycloneDX SBOM、`japicmp` API 兼容防空转守卫（`1.0.1+` 强制开启对比）及 Central Portal 发布配置。
  - 首版 API：流程引擎、Saga、开放接口签名、字段加密、业务单号、字典、特性开关、推送、文件任务、通知、操作日志、审计查询、消费端幂等等首版能力的公开类型标注 `@Beta`（`com.chaos.core.annotation.Beta`），后续 MINOR 版本可能调整，japicmp 不检查这些类型（清单见 `docs/release-governance.md`）。
  - 集成测试：Testcontainers 覆盖 MySQL / PostgreSQL 上的流程引擎契约、Saga 并发恢复、单号号段并发、审计查询与保留期、数据变更与字段加密，Redis 上的单号计数、推送转发与签名 nonce，以及 Kafka 端到端收发（CI `integration-test` 作业）。
  - 框架后台任务：Saga 恢复、流程超时扫描、审计保留期清理统一为 `PeriodicTask`，存在 `DistributedLock`（`chaos-redis-starter`）时每轮只有一个实例执行。
  - 发布流水线：`.github/workflows/release.yml` 构建示例镜像推送 GHCR，经 `scripts/deploy-k8s.sh` 部署并在滚动失败时自动回滚，支持手动回滚。
  - 生成工程验证：10 套 CLI 模板均生成应用启动测试（`test` profile 去掉外部中间件），`scripts/verify-generated-projects.sh` 逐一 `mvn verify`；`chaos generate api` 生成 `@FeignClient` 契约与对外 DTO。

### 四、接入时需注意的默认行为

- **可靠消息写入入口**：业务事务内注入 `OutboxPublisher`（`ReliableMessagePublisher` 只实现 `OutboxPublisher`，不实现 `MessagePublisher`），同时存在 `JdbcOperations` 与 Kafka/RocketMQ Template 时自动启动 Outbox 派发（需先执行建表脚本）。
- **幂等与分页默认值**：`@Idempotent` 默认要求携带幂等 key（缺失返回 400）；MyBatis 分页单页默认上限 `500`；租户拦截器与数据权限空条件默认 `DENY`。
- **可信代理与身份头**：`X-Forwarded-For` 与 `X-User-Id` / `X-Tenant-Id` 默认均不直接信任，须配置 `trusted-proxies`（网关剥离外部身份头后由内部按需开启 `trust-identity-headers`）。
- **生产环境切换**：生产 profile 下内存限流、内存幂等、内存流程引擎、空 JWT 撤销与开发期客户端配置会被阻断，上线前应引入 `chaos-redis-starter` 并按各 `docs/checklists/*.md` 完成配置。
