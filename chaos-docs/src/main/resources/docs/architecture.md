# chaos-framework Architecture

Documentation index: [index.md](index.md).

## 1. Maven Tree

目录按能力域分组，目录名与发布的 artifactId 保持一致（聚合目录本身的 artifactId 为 `*-parent`）。

```text
chaos-framework
├── pom.xml                           chaos-parent：构建插件、质量门禁、发布 profile（parent 为 chaos-dependencies）
├── chaos-dependencies                公共 BOM，也是全部依赖版本的唯一来源（无 parent）
├── chaos-foundation
│   ├── chaos-core                    请求上下文、统一结果与分页契约（core.result）、错误码、异常、幂等/锁/限流 SPI、可信代理 IP 解析（不依赖任何 chaos 模块）
│   └── chaos-domain                  仅 DDD 战术构造块：Entity/ValueObject/AggregateRoot、领域事件、仓储与规约、集成事件契约
├── chaos-process                     状态机、流程引擎（内存 / JDBC 存储）与 Saga
├── chaos-trace                       W3C trace 上下文、MDC 与日志模板、Feign 透传、Micrometer 指标约定（trace.monitor）
├── chaos-audit                       审计事件端口、日志发布器及可选 JDBC 审计持久化
├── chaos-tenant                      租户生命周期、隔离契约与 servlet 适配
├── chaos-security
│   ├── chaos-security-api            与 Spring Security 无关的安全契约（LoginUser、claims、撤销/数据权限 SPI、RBAC/ABAC 模型）
│   ├── chaos-security                Servlet 资源服务器、权限/数据权限切面
│   ├── chaos-authorization           OAuth2 授权服务器扩展
│   └── chaos-security-redis          Redis 版 JWT 黑名单与授权服务器存储
├── chaos-web                         Servlet 层：Result、异常、Trace/XSS 过滤器、限流、幂等
├── chaos-web-reactive                WebFlux 响应式业务服务栈：ReactiveResultHandler、异常、Trace、非阻塞限流与幂等
├── chaos-http-client                 服务间 HTTP/OpenFeign 客户端适配：Trace/ServiceToken 透传、Result 解包与熔断舱壁
├── chaos-service                     应用层：事务（含事务副作用）、重试、领域事件、异步上下文传播、分布式定时任务（DistributedJobRunner）
├── chaos-data
│   ├── chaos-mybatis                 MyBatis-Plus 租户/数据权限/审计填充
│   └── chaos-redis                   Redisson 锁、幂等仓储、限流、布隆过滤器、延迟队列、Caffeine+Redis 两级缓存、缓存 key 策略
├── chaos-excel                       基于 Apache POI 的流式导入导出、文档签名/Office 安全校验（文件处理，不属于数据访问）
├── chaos-mq                          消息与可靠投递（outbox）契约及可选 JDBC/Kafka/RocketMQ 适配器
├── chaos-gateway                     网关过滤器（只依赖 chaos-security-api）及可选 Nacos 动态路由
├── chaos-storage                     对象存储端口（com.chaos.storage）、本地存储及可选 OSS/MinIO 适配器
├── chaos-ai                          对话模型端口（com.chaos.ai）、OpenAI 兼容与 Claude 适配器、回退/配额/脱敏/指标/审计
├── chaos-autoconfigure               全部自动装配（com.chaos.autoconfigure.<feature>）与生产安全检查；依赖均为 optional
├── chaos-boot-parent                 业务应用推荐 parent（继承 BOM；编译、测试、repackage 约定；不含框架治理插件）
├── chaos-starters
│   ├── 场景 starter                  chaos-web-service-starter、chaos-gateway-starter、chaos-authorization-starter（一个应用选一个）
│   └── 能力 starter                  application, audit, cloud, cloud-nacos, cloud-reactive, excel, mq, mybatis,
│                                     observability, process, redis, security, storage, tenant, web, ai
├── chaos-codegen                     多模式代码生成器（DDD + 传统分层、JDBC/DDL 双输入、保护区防覆盖合并、单测生成）
├── chaos-cli                         开发者命令行工具（11 套项目模板初始化、子模块挂载、代码生成、工程合规体检、K8s 清单生成）
├── chaos-benchmarks                  核心热路径微基准压测套件（不发布）
├── chaos-archetypes                  项目脚手架：chaos-archetype-web-service / -gateway / -auth-server（发布，不进 BOM）
├── chaos-test-support                业务项目测试支持：上下文夹具、LoginUser/MockMvc、内存 RedisTemplate、Testcontainers（test scope 引入）
├── chaos-architecture-tests          仓库级架构测试与依赖方向规则（不发布）
├── chaos-examples                    example-gateway / example-auth-server / example-order（order-api+order-server）/ example-mall（DDD）/ example-crm（crm-api+crm-server）（不发布）
├── chaos-docs                        Markdown 文档（不发布）
└── chaos-python/chaos-tracing        Python 服务使用的 W3C trace / gRPC 拦截器（独立 pip 包，不参与 Maven 构建）
```

### 1.1 依赖方向规则

下图是模块依赖方向（箭头表示“依赖”，只画关键边）。规则由
`chaos-architecture-tests` 的 `DependencyDirectionArchitectureTest` 与 `LayerBoundaryArchitectureTest` 在 `./mvnw test` 阶段强制执行，
违反时测试失败并指出具体模块、文件与 import。

```mermaid
flowchart TB
    subgraph entry["使用方入口"]
        starters["chaos-*-starter<br/>（只聚合依赖）"]
    end
    autoconfigure["chaos-autoconfigure<br/>（只含装配代码，依赖全部 optional）"]
    subgraph features["功能库"]
        web["chaos-web"]
        service["chaos-service"]
        security["chaos-security"]
        authorization["chaos-authorization"]
        securityRedis["chaos-security-redis"]
        gateway["chaos-gateway（含可选 Nacos）"]
        mybatis["chaos-mybatis"]
        redis["chaos-redis"]
        excel["chaos-excel"]
        mq["chaos-mq（含可选 JDBC/Kafka/RocketMQ）"]
        storage["chaos-storage（含可选 OSS/MinIO）"]
        ai["chaos-ai（OpenAI 兼容 / Claude 适配器）"]
        audit["chaos-audit（含可选 JDBC）"]
        tenant["chaos-tenant"]
        trace["chaos-trace"]
        process["chaos-process<br/>状态机、流程引擎与 Saga（含可选 JDBC）"]
    end
    subgraph contracts["契约层"]
        securityApi["chaos-security-api<br/>（不依赖 Spring）"]
        domain["chaos-domain"]
    end
    core["chaos-core<br/>（不依赖任何 chaos 模块）"]
    testSupport["chaos-test-support<br/>（仅 test scope）"]

    starters --> autoconfigure
    starters --> features
    autoconfigure -. optional .-> features
    security --> securityApi
    authorization --> securityApi
    securityRedis --> securityApi
    gateway --> securityApi
    mybatis --> securityApi
    redis --> securityApi
    web --> trace
    web --> domain
    service --> domain
    securityApi --> core
    domain --> core
    process --> core
    redis --> core
    trace --> core
    tenant --> core
    mq --> core
    storage --> core
    ai --> core
    audit --> core
    testSupport -.-> core

    gateway -. 禁止 .-x security
    mybatis -. 禁止 .-x security
    redis -. 禁止 .-x securityRedis
    features -. 禁止 .-x autoconfigure
```

| # | 规则 | 校验 |
| --- | --- | --- |
| 1 | `chaos-core` 不依赖任何 chaos 模块，不依赖 Spring Web / Servlet / Security | `coreShouldNotDependOnOtherModulesOrWebFrameworks` |
| 2 | `chaos-security-api` 只依赖 `chaos-core`，不引用 `org.springframework.*` | `securityApiShouldOnlyDependOnCore` |
| 3 | `chaos-gateway`、`chaos-mybatis`、`chaos-redis` 只能依赖 `chaos-security-api`，不得依赖或 import `chaos-security` / `chaos-authorization` / `chaos-security-redis` | `infrastructureModulesShouldOnlyDependOnSecurityApi` |
| 4 | `chaos-redis` 不含安全领域概念（依赖、import、类名），Redis 版安全实现只在 `chaos-security-redis` | `redisShouldNotContainSecurityConcepts` |
| 5 | `@AutoConfiguration` 与 `AutoConfiguration.imports` 只在 `chaos-autoconfigure`；该模块不含 Filter / Interceptor / Repository / Service / Store / Registry 等实现 | `autoConfigurationShouldLiveInSingleModuleWithBoot3Imports`、`autoconfigureShouldOnlyContainWiring` |
| 6 | starter 不含 Java 代码，不依赖示例、测试支持和架构测试模块 | `startersShouldOnlyAggregateDependencies`、`startersShouldNotDependOnExamplesOrTestModules` |
| 7 | 只有 starter 可以依赖 `chaos-autoconfigure`，库模块与示例不得依赖 | `autoConfigurationShouldLiveInSingleModuleWithBoot3Imports` |
| 8 | `chaos-test-support` 只能以 test scope 被依赖 | `testSupportShouldOnlyBeUsedInTestScope` |
| 9 | 每个模块的 Java 包位于基础包 `com.chaos.<module>` 下，且不落入其他模块更具体的基础包；新增模块须在规则表中登记基础包 | `packagesShouldMatchModuleBasePackage` |
| 10 | 场景 starter `chaos-web-service-starter` 只聚合 6 个能力 starter（`chaos-web-starter`、`chaos-security-starter`、`chaos-tenant-starter`、`chaos-audit-starter`、`chaos-observability-starter`、`chaos-application-starter`）；能力 starter 不得依赖场景 starter | `scenarioStartersShouldOnlyAggregateCapabilityStarters` |

规则在两层执行：

- `chaos-architecture-tests`（`DependencyDirectionArchitectureTest`、`LayerBoundaryArchitectureTest`）：基于 POM XML DOM 解析、SnakeYAML 与去注释源码扫描（`ProjectModel.codeWithoutComments(...)`），不依赖业务模块，可在 `./mvnw -pl chaos-architecture-tests test` 或并行构建时独立稳定运行，同时能精确校验 POM 的 `optional` / `test` scope。
- `chaos-autoconfigure`（`ArchitectureRulesArchUnitTest`）：基于 **ArchUnit 1.4.1** 对已编译的 `com.chaos` 字节码执行类与包级依赖、注解、签名结构校验。

历史文档中出现过的 `chaos-cache`、`chaos-lock`、`chaos-idempotent`、`chaos-feign`、`chaos-nacos`、`chaos-log`、`chaos-iam`、`chaos-transaction`、`chaos-storage-document`
均已合并或收口为真实模块，不再独立存在：

| 历史名称 | 实际位置 |
| --- | --- |
| chaos-cache | 缓存 key 契约在 `chaos-redis`（`com.chaos.redis.key`），两级缓存（Caffeine L1 + Redis L2）与 `CacheAsideTemplate` 在 `chaos-redis`（`com.chaos.redis.cache`） |
| chaos-lock | 契约在 `chaos-core` 的 `com.chaos.core.lock`，Redisson 实现在 `chaos-redis` |
| chaos-idempotent | 契约在 `chaos-core` 的 `com.chaos.core.idempotent`，Redis 实现在 `chaos-redis`，`@Idempotent` 注解、key 生成与拦截器在 `chaos-web` |
| chaos-feign | OpenFeign Trace 拦截器在 `chaos-trace`（`com.chaos.trace.feign`）；Result 解包、错误翻译与受限 HTTP 客户端在 `chaos-http-client`；统一由 `ChaosCloudAutoConfiguration` 注册（`chaos-cloud-starter`） |
| chaos-nacos | `chaos-autoconfigure`（cloud.nacos） / `chaos-cloud-nacos-starter`；网关动态路由位于 `chaos-gateway`（`com.chaos.gateway.nacos`） |
| chaos-log | `chaos-trace` 的 `com.chaos.trace.log`（`MdcKeys`、`MdcSupport`、日志模板） |
| chaos-transaction | 已合并入 `chaos-service`（`TransactionExecutor`、`TransactionalSideEffects`） |
| chaos-job | 已合并入 `chaos-service`（`com.chaos.service.job.DistributedJobRunner`） |
| chaos-storage-document | 已合并入 `chaos-excel`（`FileSignatures`、`OfficeDocuments`） |

### 同名服务与框架模块

- 独立仓库 `chaos-iam` 包含 `iam-api`、`iam-client-starter`、`iam-server` 和 `iam-auth-server`。租户、用户、角色和客户端管理归 IAM。框架提供[令牌签发](modules/chaos-authorization.md)和[资源服务安全能力](modules/chaos-security.md)。
- 独立仓库 `chaos-job` 负责集中调度和执行器管理。上表的历史名称指框架内部的分布式任务工具。
- 独立仓库 `chaos-gateway` 负责平台路由与部署配置，依赖框架的 [chaos-gateway 模块](modules/chaos-gateway.md)。

## 2. Module Responsibilities

| Module | Responsibility |
| --- | --- |
| chaos-dependencies | Public BOM and single source of truth for all dependency versions. |
| chaos-foundation/chaos-core | Minimal constants (`ChaosHeaders`), request context, unified `ApiResult`/`DefaultApiResult`/`ApiResultJson`, exception contracts, idempotency/lock/rate-limit SPIs, metrics SPI and trusted-proxy client IP resolution. Depends on no chaos module. |
| chaos-foundation/chaos-domain | DDD tactical building blocks only: `Entity`, `ValueObject`, `AggregateRoot`, `DomainEvent`, `DomainException`, `Repository`, `Specification`, `IntegrationEvent`. Paging contracts live in `chaos-core` (`core.result`), the cache key strategy in `chaos-redis` (`redis.key`). |
| chaos-process | 状态机内核（`com.chaos.process.statemachine`）；流程引擎 `DefaultProcessEngine` 与存储端口 `ProcessStore`（内存 `support`、JDBC `jdbc`），支持条件网关、服务任务、会签、转办 / 委派、撤回、超时与流转历史；Saga 编排与崩溃恢复（`saga`）。 |
| chaos-trace | Trace context, W3C Trace Context compatibility, baggage, propagation headers, MDC keys and logging templates, OpenFeign trace interceptor, Micrometer observation filter and the Micrometer implementation of `ChaosMetrics` (meter names live in `chaos-core` `ChaosMeterNames`). |
| chaos-audit | Audit event model, sanitizer, default structured / async audit log publisher, and optional JDBC persistence adapter (`com.chaos.audit.jdbc`). |
| chaos-tenant | Tenant lifecycle status, plan and isolation contracts, servlet access filter. |
| chaos-security/chaos-security-api | Spring-Security-free contracts: `LoginUser`, JWT claims, revocation SPI, data scope SPI (`DataScopeContext`), RBAC/ABAC model. |
| chaos-security/chaos-security | Servlet resource server: `SecurityUtils`, RBAC/ABAC and data scope aspects, JWT/opaque token conversion. |
| chaos-security/chaos-authorization | OAuth2 Authorization Server, pluggable grant type login and token customization. |
| chaos-security/chaos-security-redis | Redis JWT blacklist (single implementation shared by auth server, resource servers and gateway), Redis ABAC policy source and Redis authorization-server stores. |
| chaos-web | MVC only: `Result`, exception, validation, trace, OpenAPI, access log, Jackson, rate limit (`ANNOTATION_ONLY` default), idempotency (+ response replay), i18n, XSS. |
| chaos-web-reactive | WebFlux business services: `ReactiveResultHandler` (`ApiResult` wrap), `ReactiveGlobalExceptionHandler`, `ReactiveTraceWebFilter` (Reactor Context + full-signal MDC bridge), `ReactiveAccessLogWebFilter`, `ReactiveBearerAuthenticationWebFilter` (JWT/Opaque + revocation), non-blocking Redisson/InMemory rate limit & idempotency, `@Sensitive`/`SafeLong` Jackson customization, SpringDoc OpenAPI wrapper, and governed `@LoadBalanced WebClient`. |
| chaos-http-client | Inter-service HTTP (`ServiceHttpClient`/`ServiceHttpClients`, `ServiceRestClients`, `ResilientHttpRequestInterceptor`) and OpenFeign adapters (`ChaosFeignResultDecoder`, `ChaosFeignErrorDecoder`, `ChaosResilientFeignClient`, `ServiceTokenFeignInterceptor`) backed by `chaos-core` `ResilienceRegistry`. |
| chaos-service | Application layer utilities: transaction (`TransactionExecutor`, `TransactionalSideEffects`), retry, domain events, async & virtual-thread context propagation (`TraceContextTaskDecorator`, `SecurityContextPropagation`), and distributed scheduled jobs (`com.chaos.service.job.DistributedJobRunner`). |
| chaos-data/chaos-mybatis | MyBatis Plus pagination, audit fill (`Clock`), tenant plugin, data scope, optimistic lock, logic delete base entity, snowflake ID generator. |
| chaos-data/chaos-redis | Redisson lock, bloom filter, delay queue, Redis idempotency, cluster rate limit, Lua script, prefixed cache keys, Caffeine+Redis `TwoLevelCacheManager` and `CacheAsideTemplate`. |
| chaos-excel | Apache POI based XLSX import/export, multi-sheet templates, error reports and document magic-number / ZIP guards (`FileSignatures`, `OfficeDocuments`). |
| chaos-mq | Message envelope, publisher, consumer, idempotent consumer, reliable outbox contracts (`OutboxHealth`), and optional JDBC/Kafka/RocketMQ adapters (`mq.jdbc`, `mq.kafka`, `mq.rocketmq`). |
| chaos-gateway | Gateway filters for auth, RBAC/ABAC access control, tenant, rate limit, gray, blacklist, access log, trace, and optional Nacos dynamic route repository (`com.chaos.gateway.nacos`). |
| chaos-storage | Object storage port, argument validation, upload policy, local storage, and optional Aliyun OSS / MinIO adapters (`com.chaos.storage.oss`, `com.chaos.storage.minio`). |
| chaos-ai | Vendor-neutral chat model port (`ChatModel`, `ChatModels`, streaming, tool calls, capability checks, `AiException`) an OpenAI-compatible adapter (`com.chaos.ai.openai`) for domestic models and private deployments, a Claude adapter on the official SDK (`com.chaos.ai.anthropic`, optional), and fallback / token quota / input masking / metrics / audit decorators (`com.chaos.ai.support`). |
| chaos-autoconfigure | All auto-configurations (one package per feature), startup diagnostics (`ChaosBuiltInDiagnosticRules`), runtime health and production safety checks; ArchUnit bytecode checks live in tests; every feature library is optional. |
| chaos-starters/chaos-cloud-* | OpenFeign + `chaos-http-client` (`chaos-cloud-starter`), reactive load-balanced clients without Feign (`chaos-cloud-reactive-starter`) and Nacos discovery/config conventions (`chaos-cloud-nacos-starter`). |
| chaos-archetypes | Maven archetypes generating ready-to-run web-service (incl. layered Dockerfile), gateway and auth-server projects on `chaos-boot-parent`; verified end to end by `scripts/verify-generated-projects.sh`. Not in the BOM. |
| chaos-test-support | Test fixtures for business projects: context extension, LoginUser/MockMvc helpers, in-memory RedisTemplate, Testcontainers property registration, `DddArchitectureAssertions`, `LayeredArchitectureAssertions`, production-safety runner helpers. Test scope only. |
| chaos-architecture-tests | Repository-level POM/source architecture governance tests; not published. |
| chaos-boot-parent | Recommended parent for business applications: inherits the BOM, Java 21, `-parameters`, surefire/failsafe and `repackage`; carries no framework governance plugins. |
| chaos-codegen | Spring-free code generator: SQL DDL / JDBC input, DDD or layered output, `custom-imports` & preserve regions, annotation auto-detection, `TEST` unit test generation, generation manifest that refuses to overwrite hand-edited files. Tooling only. |
| chaos-cli | Developer CLI (`scripts/chaos`): 11 project templates (`chaos create project|service|module`) with design-doc templates, code generation, Docker/K8s manifests, `doctor` convention checks. Depends only on `chaos-codegen`. |
| chaos-benchmarks | Hot-path micro-benchmarks run as tests; not published. |
| chaos-examples | Runnable reference services (gateway, auth server, order, mall, crm); not published. |
| chaos-docs | This documentation; not published. |
| chaos-python/chaos-tracing | W3C trace context, ASGI/WSGI middleware and gRPC interceptors for Python services; built and tested by the CI `python` job. |

### 2.1 Servlet 与 WebFlux 能力矩阵

业务服务默认使用 Servlet 栈（`chaos-web-service-starter`）。`chaos-web-reactive` 只提供 WebFlux 的基础设施，下列能力**仅支持 Servlet**，
在 WebFlux 应用中对应的自动装配不生效，也不会报错：

| 能力 | Servlet | WebFlux | 说明 |
| --- | --- | --- | --- |
| 统一响应、异常、Trace（含全信号 MDC）、访问耗时、限流、幂等 | ✅ | ✅ | WebFlux 由 `chaos-web-reactive` 提供非阻塞实现（含 Redisson 限流/幂等桥接与错误文案 i18n） |
| `@Sensitive` 脱敏、`SafeLong` 序列化、OpenAPI `ApiResult` 包装 | ✅ | ✅ | `ChaosWebReactiveAutoConfiguration` 对齐 Jackson 与 SpringDoc WebFlux 模型包装 |
| 租户准入过滤器与受治理出站客户端 | ✅ | ✅ | WebFlux 提供 `ReactiveTenantAccessWebFilter`（`chaos.tenant.filter.*`）与 `@LoadBalanced WebClient` |
| 字典翻译 `@Dict`、`/api/dicts/items` | ✅ | ❌ | `DictJacksonModule` 在 `chaos-web` 中注册 |
| SSE 推送 `PushService` | ✅ | ❌ | 基于 `SseEmitter`；WebFlux 可直接返回 `Flux<ServerSentEvent>` |
| 开放接口签名 `ApiSignatureFilter` | ✅ | ❌ | Servlet Filter；网关场景在网关侧校验或转发至 Servlet 服务 |
| JWT/Opaque 资源服务器、`@Permission`、数据权限 | ✅ | 部分 | WebFlux 由 `ReactiveBearerAuthenticationWebFilter` 校验 JWT/Opaque 令牌与撤销黑名单（`ReactiveSecurityWebFilter` 负责查询参数 XSS 与安全响应头）；`@Permission` / `@DataScope` 切面读取线程绑定的登录用户，在 WebFlux 中不可靠，不要使用 |
| 特性开关、业务单号、通知、文件任务 | ✅ | ✅ | 与 Web 栈无关 |
| 操作日志 `@OperationLog`、数据变更、MyBatis 租户行 | ✅ | 需桥接 | 这些能力读取线程绑定的 `RequestContext`，见下文 |

WebFlux 中请求上下文保存在 Reactor `Context`（`ReactiveRequestContext.current()`），不在线程变量里。调用阻塞的 MyBatis 或带 `@OperationLog`
的服务时，在切换到 `boundedElastic` 的同一段代码里恢复上下文，结束后清理：

```java
return ReactiveRequestContext.current()
        .defaultIfEmpty(RequestContextSnapshot.empty())
        .flatMap(snapshot -> Mono.fromCallable(() -> {
            RequestContext.set(snapshot);
            try {
                return orderService.create(command);
            } finally {
                RequestContext.clear();
            }
        }).subscribeOn(Schedulers.boundedElastic()));
```

大量阻塞调用的业务服务建议直接使用 Servlet 栈（配合虚拟线程），不要在 WebFlux 中逐处桥接。

## 3. Version Matrix

| Component | Version |
| --- | --- |
| Java | 21 |
| Spring Boot | 4.2.0（Spring Framework 7.1、Spring Security 7.2） |
| Spring Cloud | 2026.0.0 |
| Spring Cloud Alibaba | 2025.1.0.0 |
| Jackson | 3.x（`tools.jackson`；注解仍在 `com.fasterxml.jackson.annotation`） |
| Testcontainers | 2.0.5 |

所有版本定义在 `chaos-dependencies/pom.xml`。Spring Cloud 2026.0.x 与 Spring Boot 4.2.x 对齐。Spring Cloud Alibaba 暂无面向 Boot 4.2 的版本，
目前使用面向 Boot 4.0 的 2025.1.0.0（框架只用到其 Nacos 发现/配置 starter），SCA 发布 2026.0.x 后跟进。需要停留在 Spring Boot 3.5 的项目请使用 chaos-framework 3.0.x。

Detailed release rules, BOM governance, starter dependency trees and API compatibility checks are documented in [release-governance.md](release-governance.md).

## 4. Starter Rules

Starters are dependency aggregators only (`chaos-autoconfigure` + feature libraries + third-party frameworks). All auto-configuration lives in the single `chaos-autoconfigure` module and is loaded through one file:

```text
META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports
```

`spring.factories` is not used.

## 5. Business Project Structure

```text
order-service
├── order-bootstrap
│   └── src/main/java/com/chaos/order/OrderApplication.java
├── order-adapter
│   ├── web
│   ├── persistence
│   ├── mq
│   └── client
├── order-application
│   ├── command
│   ├── query
│   └── service
├── order-domain
│   ├── model
│   ├── repository
│   ├── service
│   └── event
└── order-infrastructure
    ├── mapper
    ├── repository
    ├── config
    └── gateway
```

Dependency direction:

```text
adapter -> application -> domain
infrastructure -> domain
bootstrap -> adapter + infrastructure + application
domain -> no framework infrastructure
```

## 6. Package Convention

All framework packages start with `com.chaos`. Each module owns exactly one base package
`com.chaos.<module>` (for example `chaos-security-api` → `com.chaos.security.api`,
`chaos-audit` → `com.chaos.audit`, `chaos-autoconfigure` → `com.chaos.autoconfigure.<feature>`),
so a fully qualified class name tells which artifact to depend on and no package is split across jars.
The mapping is enforced by rule 9 in section 1.2.

Recommended business package:

```text
com.chaos.{boundedContext}
├── bootstrap
├── adapter
│   ├── web
│   ├── persistence
│   ├── mq
│   └── rpc
├── application
│   ├── command
│   ├── query
│   └── service
├── domain
│   ├── model
│   ├── repository
│   ├── event
│   └── service
└── infrastructure
    ├── config
    ├── persistence
    ├── cache
    └── client
```

## 7. 数据访问约定

| 数据 | 使用 | 原因 |
| --- | --- | --- |
| 业务表 | MyBatis-Plus（`chaos-mybatis`） | 自动应用租户、数据权限、字段加密与变更记录 |
| 框架自有表（Outbox、Inbox、流程、Saga、审计、单号、文件任务、提示词、知识库） | `spring-jdbc`（optional） | 不强迫使用方选择 ORM；后台任务需要跨租户处理；与 MyBatis 使用同一数据源时共用事务 |

新增框架自有表时：

1. JDBC 不经过 MyBatis 插件。面向用户的列表查询必须带租户条件；按 ID 读取的，由上层服务核对租户，并补充跨租户测试。
2. 可配置的表名用 `chaos-core` 的 `SqlIdentifiers` 校验，数据库差异用 `DatabaseType` 判断，不自行编写正则。
3. 提供 MySQL、PostgreSQL 与 H2 建表脚本，并编写真实数据库上的集成测试。
4. 在 `LayerBoundaryArchitectureTest#jdbcAccessShouldStayInRegisteredStores` 登记新的存储类。

业务代码不直接使用 `JdbcTemplate` 访问业务表，否则会绕过租户隔离与数据权限。

## 8. 模块粒度决策

每个能力域拆成三层：核心契约（不依赖 Spring，放在 `chaos-core` 或对应功能库）、集中的自动装配（`chaos-autoconfigure`，功能库与三方框架均为 optional）、
纯依赖聚合的 starter（无 Java 代码）。

**为什么锁、幂等、缓存没有独立模块**：这些契约只有少量接口，独立成模块会让 BOM、starter 与文档的维护成本远大于收益。
锁与幂等契约放在 `chaos-core`，Redis 实现与缓存 key 策略放在 `chaos-redis`，Web 幂等拦截器在 `chaos-web`；
OpenFeign 透传拦截器与 MDC 日志模板在 `chaos-trace`，Nacos 约定在 `chaos-autoconfigure` 的 `cloud.nacos` 包。

设计原则：

- 核心契约不依赖 Spring，领域层可以独立测试与复用；`chaos-domain` 只放 DDD 战术构造块，分页等通用结果契约在 `chaos-core`。
- 自动装配集中在一个模块，装配顺序、条件与可选依赖在一处治理；starter 按能力域拆分，业务方按需引入。
- 目录按能力域分组（`chaos-foundation`、`chaos-security`、`chaos-data`、`chaos-starters` 等聚合目录只做归类，不产生坐标），目录名与 artifactId 一致。
- 契约与实现分离：`chaos-security-api` 不依赖 Spring Security，网关、持久层与 Redis 适配只依赖它；Redis 版安全实现集中在 `chaos-security-redis`。
- 面向使用方的测试支持（`chaos-test-support`，test scope）与仓库治理测试（`chaos-architecture-tests`）分开。
- 开发工具（`chaos-cli`、`chaos-codegen`、`chaos-benchmarks`）不被任何运行时模块依赖。
- 以上边界由 `DependencyDirectionArchitectureTest` 与 `LayerBoundaryArchitectureTest` 固化（见 [1.1 依赖方向规则](#11-依赖方向规则)），新增模块需要登记基础包。

已合并或取消的模块：`chaos-audit-jdbc-starter`（JDBC 审计适配器并入 `chaos-audit`）、`chaos-gateway-nacos` 与其 starter（并入 `chaos-gateway` 与 `chaos-cloud-nacos-starter`）、
`chaos-auth-server-starter`（并入 `chaos-authorization-starter`）、`chaos-process-*-starter`、`chaos-mq-jdbc-starter`、`chaos-job-starter`。

## 9. 专题文档

可观测性、审计、租户、可靠消息、授权等能力的完整说明在各自文档中，本文只描述架构与边界：

| 主题 | 文档 |
| --- | --- |
| 链路追踪、日志、Prometheus / SkyWalking / OpenTelemetry 接入 | [chaos-trace](modules/chaos-trace.md)、[日志约定](capabilities/logging.md)、[指标](capabilities/metrics.md) |
| 审计 | [chaos-audit](modules/chaos-audit.md) |
| 多租户与数据权限 | [chaos-tenant](modules/chaos-tenant.md)、[多租户指南](guides/multi-tenant-guide.md) |
| 可靠消息与 Outbox | [chaos-mq](modules/chaos-mq.md) |
| 授权服务器与访问控制 | [chaos-authorization](modules/chaos-authorization.md)、[访问控制](capabilities/access-control.md) |
| 测试与 CI | [测试与 CI](testing-and-ci.md) |
| 业务项目规范 | [开发规范](standards/development-standards.md)、[设计文档规范](standards/design-document-standards.md) |
| 待办与演进 | [优化路线](optimization-roadmap.md) |
