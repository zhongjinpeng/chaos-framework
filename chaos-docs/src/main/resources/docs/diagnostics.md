# 运行诊断：启动报告、Actuator Health 与可操作的错误提示

使用方最常见的两个问题是"我引入的功能到底生效了没有"和"启动失败了该改什么"。chaos 在 `chaos-autoconfigure` 中提供三件工具：

1. **启动报告**：应用启动完成后在日志中输出一次，只保留运行摘要、完整访问地址和需要处理的诊断提示。
2. **`/actuator/health`**：通过 `chaosRuntime` 健康组件返回完整诊断报告，不再增加独立的 Chaos 端点。
3. **可操作的错误提示**：框架抛出的启动失败与配置错误统一使用"问题 / 原因 / 怎么修"格式。

## 1. 启动报告

引入任意 chaos starter 即默认开启。下面是 example-gateway 在本地启动时的真实输出：

```text
Chaos 启动报告 | 应用 example-gateway | profile [default] | 生产模式 否 | fail-fast 开
  运行环境  类型=REACTIVE | 绑定地址=0.0.0.0 | 应用端口=8080 | 管理端口=8080
  访问地址（3）
    application      http://localhost:8080/ [已启用]
    actuator         http://localhost:8080/actuator [已暴露]
    health           http://localhost:8080/actuator/health [已暴露]
  诊断（1）
    [INFO] production-safety：当前使用开发用实现 InMemoryRateLimiter，以生产 profile 启动时会被生产安全检查阻断
           怎么修：上线前引入 chaos-redis-starter 并配置 spring.data.redis.*，Redis 实现会自动替换这些兜底实现
```

没有诊断提示时不输出“诊断（0）”；功能清单和配置明细统一通过 `/actuator/health` 查询。

阅读方式：

| 区块 | 含义 |
| --- | --- |
| 抬头 | 应用名、激活的 profile、是否被识别为生产模式（决定生产安全检查是否生效）、fail-fast 是否开启 |
| 运行环境 | Web 类型、绑定地址、实际应用端口和管理端口 |
| 访问地址 | 应用、Actuator、Health、OpenAPI 和 Swagger UI 等入口的完整 URL 及启用/暴露状态 |
| 诊断 | 内置规则与业务自定义规则的提示，按 ERROR → WARN → INFO 排序，每条都带"怎么修" |

完整报告中的“是否启用”以自动装配类是否注册为 Bean 为准，“未启用原因”直接取自 Spring Boot 的
`ConditionEvaluationReport`（与 `--debug` 输出同源），不会与真实装配结果不一致。

配置：

| 配置项 | 默认值 | 说明 |
| --- | --- | --- |
| `chaos.diagnostics.enabled` | `true` | 诊断总开关：关闭后不输出启动报告，也不做运行栈混用检查与 outbox 建表检查（旧配置键检查与 `chaosRuntime` 健康组件不受影响） |
| `chaos.diagnostics.startup-report.level` | `info` | `info` 或 `debug`；设为 `debug` 后只在 `logging.level.com.chaos.StartupReport=debug` 时可见 |
| `chaos.diagnostics.startup-report.identifiers` | 空 | 追加到报告抬头的自定义标识，见下节 |

日志 logger 名固定为 `com.chaos.StartupReport`，可以单独调整级别或输出目标。

功能状态、YAML 配置、系统环境变量和 JVM 属性不会写入启动日志，避免日志体积膨胀及运行环境信息进入日志采集系统；
这些明细统一放在下文的 `/actuator/health` 中。

### 自定义启动标识

报告抬头默认只有应用名、profile、生产模式和 fail-fast。排查线上问题时通常还要知道是哪个版本、哪个实例、哪个机房，
这些信息可以追加成抬头下的一行「标识」：

```text
Chaos 启动报告 | 应用 example-gateway | profile [prod] | 生产模式 是 | fail-fast 开
  标识  版本=1.4.2 | 构建号=3871 | 实例=gateway-7d9f6c | 可用区=cn-hangzhou-b
```

构建期就确定的静态值写配置：

```yaml
chaos:
  diagnostics:
    startup-report:
      identifiers:
        "[版本]": "@project.version@"     # Maven 资源过滤注入
        "[构建号]": "${BUILD_NUMBER:}"    # CI 环境变量
        region: cn-hangzhou
```

> 中文等非「小写字母 / 数字 / 短横线」的 key **必须**写成 `"[中文]"`。Spring Boot 的宽松绑定会把不认识的
> 字符从属性名里剥掉，直接写 `版本:` 会让整段 map 退化成一个字符串，启动时报
> `No converter found ... to type java.util.Map`。纯英文小写 key（如 `region`）不需要方括号。

只有运行期才知道的值（容器 hostname、Pod 名、可用区、灰度标签）注册 `ChaosStartupIdentifierContributor` Bean：

```java
@Bean
ChaosStartupIdentifierContributor deploymentIdentifiers(Environment environment) {
    return () -> Map.of(
            "实例", System.getenv().getOrDefault("HOSTNAME", "unknown"),
            "可用区", environment.getProperty("cloud.zone", "unknown"));
}
```

规则：

- 可以注册多个贡献者，按 Bean 顺序合并；同名 key **以配置为准**。这样线上临时要把某个标识改掉
  （比如把机房标成"灰度"）只需改配置，不必改代码重新发布。
- 贡献者抛异常只记 debug 日志，不影响启动，其余标识照常输出——标识是辅助信息，不该成为启动的新失败点。
- 值经过与其他配置相同的脱敏：键名含 `password` / `secret` / `token` 等字样时只显示掩码。
- 标识同时出现在启动日志和 `/actuator/health` 的 `chaosRuntime` 详情中，两处内容一致。

### 框架 banner

`chaos-autoconfigure` 内置了一个带框架版本号的 banner，**引入任一 starter 即生效，不需要配置**：

```
       __
   ___/ /  ___ ____  ___
  / __/ _ \/ _ `/ _ \/ _ \
  \__/_//_/\_,_/\___/___/

 :: Chaos Framework ::   (v1.0.0)
 :: Spring Boot ::       (v3.5.16)
 :: 应用 ::              demo-service  (v1.0.0-SNAPSHOT)
 :: profile ::           dev
```

版本号在框架构建期由 Maven 资源过滤烧入，因此显示的一定是**实际引入的**框架版本，
而不是某处手写的数字。

要换成自己的，按优先级从高到低有三条路：

| 想要 | 怎么做 |
| --- | --- |
| 用自己的 banner | 放 `src/main/resources/banner.txt`。应用自己的资源在 classpath 上排在依赖 jar 之前（可执行 jar 里 `BOOT-INF/classes` 先于 `BOOT-INF/lib`），因此它天然覆盖框架那份 |
| 指定任意位置 | `spring.banner.location=classpath:my/banner.txt`；写 `classpath:com/chaos/banner.txt` 则是显式要框架那份（应用同时有自己的 `banner.txt` 时也照用框架的） |
| 一个都不要 | `spring.main.banner-mode=off` |

实现上，框架把同一份 banner 同时打包到 `classpath:banner.txt`（Spring Boot 未配置
`spring.banner.location` 时的默认查找位置）和 `classpath:com/chaos/banner.txt`（显式引用用）。
不是在运行期改默认值：banner 在 `SpringApplication#run` 里于容器刷新之前就已打印，那时自动装配还没跑，
而能赶在它之前的 `EnvironmentPostProcessor` 需要 `spring.factories`（本仓库禁用）。

应用版本那一行（`${application.formatted-version}`）读的是 jar 的 `MANIFEST.MF` 里的
`Implementation-Version`。`maven-jar-plugin` 默认不写这个条目，所以 `chaos-boot-parent` 替业务方开了
`addDefaultImplementationEntries`；用自己公司级 parent（只 import BOM）的项目要自己配上，
否则那一段是空的。

## 2. `/actuator/health`

存在 Spring Boot Actuator 时，框架自动注册名为 `chaosRuntime` 的健康组件。它不探测外部依赖，状态固定为
`UP`，完整信息位于聚合健康响应的 `components.chaosRuntime.details`：

- 应用名、服务版本、构建时间、启动时间、运行时长、profile、生产模式与 fail-fast 状态；
- 已启用的框架能力及关键配置；未引入模块不再作为“缺少依赖”输出；
- 诊断问题和修复建议；
- Web 类型、绑定地址、应用端口、管理端口和完整访问 URL；
- YAML 配置来源及声明键的最终生效值；
- 与应用、Spring、Java 和部署环境相关的系统环境变量；
- Java、操作系统及 Spring 运行参数等必要 JVM 系统属性。

空的标识、诊断、配置项不会输出。`PATH`、`HOME`、完整 classpath、IDE 调试参数等既冗长又可能暴露
运行目录的信息默认被过滤；密钥、令牌、密码和连接串凭据继续统一脱敏。

只需调用标准聚合健康端点：

```bash
curl http://localhost:8080/actuator/health
```

详情结构（节选）：

```json
{
  "status": "UP",
  "components": {
    "chaosRuntime": {
      "status": "UP",
      "details": {
        "application": "example-order-service",
        "serviceVersion": "1.4.2",
        "buildTime": "2026-10-10T06:55:00Z",
        "startedAt": "2026-10-10T07:00:00Z",
        "uptimeSeconds": 90,
        "activeProfiles": ["dev"],
        "productionMode": false,
        "failFast": true,
        "features": [
          {"name": "web"}
        ],
        "runtime": {
          "webApplicationType": "SERVLET",
          "bindAddress": "0.0.0.0",
          "applicationPort": 8080,
          "managementPort": 8080,
          "endpoints": [],
          "configurationSources": ["class path resource [application.yml]"],
          "effectiveYamlConfiguration": {"spring.datasource.password": "******"},
          "systemEnvironment": {"SPRING_PROFILES_ACTIVE": "dev"},
          "jvmSystemProperties": {"java.version": "21.0.10", "os.arch": "aarch64"}
        }
      }
    }
  }
}
```

Chaos 默认将 `management.endpoint.health.show-components` 和 `show-details` 设为 `always`，业务服务无需重复配置。
同时默认关闭没有实际依赖探测价值的 `ping`、空 SSL、refresh scope 以及未初始化的 Discovery 健康项，保留磁盘、
数据库、Redis 等真实依赖指标。所有默认值使用最低优先级，业务配置可以覆盖。

生产环境同样可以使用 `always`，但**必须拆分独立内部管理端口**（推荐统一配置 `management.server.port: 9090`，不经外部 Ingress 暴露，由 K8s `NetworkPolicy` 限制仅集群探针与 Prometheus `ServiceMonitor` 可访问；主业务端口默认仅开放 `/actuator/health/**`，不开放 `/actuator/prometheus`）。框架会屏蔽键名含
`password`、`secret`、`token`、`private-key`、`access-key`、`api-key` 的值，
并清理 URL 凭据、查询参数、Bearer token 和 JVM `-D` 敏感参数，但键名和运行环境结构本身仍可能属于敏感信息。

三类配置明细默认采集并筛选，可用一个开关整体关闭；关闭后仍保留运行摘要和完整 URL：

```yaml
chaos:
  diagnostics:
    runtime-health:
      include-configuration-details: false
```

| 配置项 | 默认值 | 说明 |
| --- | --- | --- |
| `chaos.diagnostics.runtime-health.include-configuration-details` | `true` | 是否在 `chaosRuntime` 健康详情中包含 YAML 生效配置、系统环境变量和 JVM 属性 |

## 3. 诊断规则

### 内置规则

| 规则 | 级别 | 触发条件 | 怎么修 |
| --- | --- | --- | --- |
| Redis key 前缀 | WARN | 启用 redis 且 `chaos.redis.key-prefix` 为空 | `chaos.redis.key-prefix=${spring.application.name}` |
| 开发用实现提前提示 | INFO | 非生产模式下容器中有 `InMemoryRateLimiter` / `InMemoryIdempotentRepository` / `NoopJwtRevocationService` | 上线前引入 `chaos-redis-starter` |
| 网关签发方 / 受众 | WARN | 网关开启 JWT 验签但 `spring.security.oauth2.resourceserver.jwt.issuer-uri` 或 `audiences` 为空 | 配置 issuer-uri 与 audiences |
| 可信代理 | INFO / WARN | 配置了 `server.forward-headers-strategy` 却没有 `trusted-proxies`（INFO）；开启 `trust-identity-headers` 却没有可信代理（WARN） | 配置 `chaos.web.forwarding.trusted-proxies` / `chaos.web.forwarding.trusted-proxies` |
| 生产安全被放宽 | WARN | 生产模式下 `chaos.production-safety.fail-fast=false` 或 `allow-unsafe-defaults=true` | 迁移完成后删除放宽配置 |
| 响应式应用混入 chaos-web | WARN | 网关应用类路径中存在 chaos-web | 网关服务移除 `chaos-web-starter` / `chaos-web-service-starter` |
| 动态授权策略来源缺失 | WARN | `chaos.security.access.policy-source=redis` 但容器中没有 `AuthorizationPolicySource` | 引入 `chaos-redis-starter`，或把 `policy-source` 改回 `config` |

### 自定义规则

注册 `ChaosDiagnosticRule` Bean 即可，结果会出现在启动报告与 `/actuator/health` 中：

```java
@Bean
ChaosDiagnosticRule orderTimeoutRule() {
    return context -> context.property("order.payment.timeout").isEmpty()
            ? List.of(new ChaosFeatureReport.Finding(
                    ChaosFeatureReport.Severity.WARN, "order",
                    "未配置 order.payment.timeout，将使用 30 分钟默认值",
                    "按业务 SLA 配置 order.payment.timeout"))
            : List.of();
}
```

规则约定：只读取环境与容器状态（`ChaosDiagnosticContext` 提供 `property`、`listProperty`、`hasBeanOfType` 等方法，不会触发 Bean 创建）；不要访问外部系统；抛出的异常会被忽略，不影响启动。

## 4. 启动失败与配置错误提示目录

框架抛出的配置类异常统一为 `ChaosDiagnosticException`（继承 `IllegalStateException`），消息格式：

```text
问题：……
原因：
  - ……
怎么修：
  - ……
```

| 场景 | 何时出现 | 行为 |
| --- | --- | --- |
| 生产安全检查未通过 | 生产模式下容器中存在开发用实现 | 阻断启动；列出每个违规实现、替换建议、**Bean 名称**与放行名称，以及 `fail-fast` / `allow-unsafe-defaults` / `allowed-unsafe-defaults` 放行开关 |
| 使用了 2.0.0 已改名或删除的配置项 | Environment 中存在映射表 `META-INF/chaos/renamed-properties.properties` 里的旧键（含列表/Map 子键与环境变量写法） | 阻断启动，逐条列出“旧键 → 新键”或删除说明及来源；可用 `scripts/migrate-config.py` 批量改写，对照表见 [upgrade.md](upgrade.md) |
| 授权服务器生产安全检查未通过 | 生产模式下授权服务器使用默认密钥、临时 JWK、localhost issuer、内存存储等 | 阻断启动；列出违规项和对应的放行名称（与业务服务共用 `chaos.production-safety.fail-fast` / `allowed-unsafe-defaults`） |
| Servlet 与 WebFlux 运行栈混用 | Servlet 应用的类路径中存在 chaos-gateway（通常是同时引入了网关与业务服务 starter） | 阻断启动；说明网关/业务服务分别应移除哪个 starter；`chaos.diagnostics.enabled=false` 可关闭 |
| 网关缺少 JWT 解码器 | `chaos.security.enabled=true`、token 类型 JWT、开启验签，但未配置 `spring.security.oauth2.resourceserver.jwt.jwk-set-uri` 也没有自定义 `ReactiveJwtDecoder` | 阻断启动（此前会在运行期对所有请求返回 401） |
| 网关未限定签发方、受众或缺少 Redis 黑名单 | 开启网关 JWT 验签但未配置 `spring.security.oauth2.resourceserver.jwt.issuer-uri` / `audiences`，或仍使用 `NoopJwtRevocationService` | 开发模式启动输出 WARN/INFO 诊断；**生产模式下按 `chaos.production-safety` 默认阻断启动** |
| opaque introspection 缺少凭据 | `spring.security.oauth2.resourceserver.opaquetoken.introspection-uri` 已配置但缺少 `client-id` / `client-secret` | 阻断启动，指出缺少的配置项 |
| outbox 表不可访问 | 存在 JDBC outbox 仓储，但表不存在或无权限 | 启动 WARN（不阻断），给出按数据库方言选择的建表脚本路径 `classpath:db/chaos-mq-outbox-schema-{mysql,postgresql,h2}.sql`；`chaos.diagnostics.enabled=false` 可关闭 |
| 缺少租户上下文 | 多租户 SQL 执行时当前线程没有租户（默认 `missing-tenant-behavior=DENY`） | SQL 执行失败；说明常见来源（未认证、任务/消息线程未建立上下文）与处理方式 |
| 租户 ID 格式非法 | 租户 ID 不匹配 `chaos.mybatis.tenant.id-pattern` | SQL 执行失败；**不回显租户值本身**（可能是注入载荷），只给出长度与白名单 |

### 为什么不用 FailureAnalyzer

Spring Boot 3.5 只从 `META-INF/spring.factories` 加载 `FailureAnalyzer`，而本项目禁止 `spring.factories`（结构检查与架构测试都会拦截）。
可操作的指引已经写进 `ChaosDiagnosticException` 的消息，Spring Boot 启动失败时会原样输出在日志中，效果与 FailureAnalyzer 等价，
也不需要为此开例外。第三方代码可以通过 `ChaosDiagnosticException#getDiagnostic()` 拿到结构化的问题、原因与修复建议。

## 5. 常见问题

### 启动失败：`生产安全检查未通过，容器中存在 N 个只适用于开发环境的实现`

以生产 profile（默认 `prod` / `production` / `prd`，由 `chaos.production-safety.profiles` 决定）启动时，仍在使用内存限流、内存幂等或空操作 JWT 撤销等单机实现。异常消息逐项列出了需要替换的 Bean。
引入 `chaos-redis-starter` 并配置 `spring.data.redis.*`，自动装配会改用 Redis 实现；逐项核对 [生产检查清单](checklists/web-service.md)。

### SQL 执行报错：`Missing tenant id for MyBatis tenant SQL rewrite`

开启了多租户隔离且 `chaos.mybatis.tenant.missing-tenant-behavior` 为默认的 `DENY`，当前线程没有租户上下文，常见于定时任务、MQ 消费与自建线程池。
异常消息中已列出修复方式：任务使用 `DistributedJobRunner`，消息消费使用 `ContextRestoringMessageConsumer`，异步任务使用框架装配的线程池
（`TraceContextTaskDecorator` 传播上下文）；确实不需要租户隔离的表加入 `chaos.mybatis.tenant.ignore-tables`。

### 返回 `String`、文件流或 `ResponseEntity` 时被包装成 `Result`？

不会。统一响应包装只在选中 Jackson 转换器时生效，`String`、`StreamingResponseBody`、`ResponseEntity` 与已经是 `Result` 的返回值保持原样。

### 多实例部署时雪花 ID 重复？

`chaos.mybatis.id-generator.node-allocation` 默认为 `auto`：当容器存在 Redisson（引入了 `chaos-redis-starter`）且未显式指定静态 `worker-id` / `datacenter-id` 时，框架会自动通过 `RedissonSnowflakeNodeAllocator` 基于 Redis 租约分配集群唯一节点号（租约意外失效后立即拒绝发号防冲突）。若未引入 Redis 且未显式配置静态 `worker-id`，生产模式下会被启动检查拦截（开发模式按网卡推断仅作单机调试）；无 Redis 集群请为每个实例注入唯一 `worker-id` / `datacenter-id`，或引入 `chaos-redis-starter` 保持 `node-allocation=auto`（亦可强制设为 `redis`）。

## 6. 可选 Actuator 运维端点总表（默认全部关闭）

除始终注册在 `/actuator/health` 下的只读健康组件（`chaosRuntime`、`chaosMqOutbox`）外，各业务模块还提供 **5 个可选的 Actuator 运维治理端点**，用于线上应急排障、死信重放、异常 Saga 恢复与强制下线。

| Actuator 端点 ID | 所属模块 | 显式启用开关（默认均为 `false`） | 支持操作与能力摘要 | 详情参考 |
| --- | --- | --- | --- | --- |
| `chaosAuthSessions` | `chaos-authorization` | `chaos.authorization.session-endpoint.enabled=true` | `GET` 按 `tenantId` / `userId` 查询脱敏活跃会话摘要（上限 500 条）；`DELETE` 按 `authorizationId`、用户或整租户强制下线并同步拉黑 JWT | [chaos-authorization](modules/chaos-authorization.md) |
| `chaosMqOutboxOps` | `chaos-mq` | `chaos.mq.outbox.ops-endpoint.enabled=true` | `GET` 查询各状态统计与死信列表；`POST` 单条（`messageId`）或批量重放死信；`DELETE` 清理早于保留期的历史死信 | [chaos-mq](modules/chaos-mq.md) |
| `chaosProcessOps` | `chaos-process` | `chaos.process.ops-endpoint.enabled=true` | `GET` 分页查询 `COMPENSATION_FAILED` 等状态 Saga 实例；`POST` 触发补偿重试（`retry`）或人工结单（`resolve`）；`DELETE` 清理过期终态 Saga 与已完结流程 | [process-engine](capabilities/process-engine.md) |
| `chaosAuditEvents` | `chaos-audit` | `chaos.audit.jdbc.query-endpoint.enabled=true` | `GET` 按租户、主体、动作前缀、结果与时间范围跨租户分页检索 JDBC 审计事件（单页上限 200） | [chaos-audit](modules/chaos-audit.md) |
| `chaosFileTasks` | `chaos-service` | `chaos.service.file-task.ops-endpoint.enabled=true` | `GET` 按状态或提交人分页查询异步导入导出任务；`POST` 手工触发超时僵死任务回收（`sweep`）或过期结果清理（`purge`） | [file-task](capabilities/file-task.md) |

**生产安全边界（强制要求）**：

1. **双重显式开启**：端点既需将对应的 `*.enabled=true` 打开，又需加入 `management.endpoints.web.exposure.include` 列表才会对外暴露。
2. **严禁挂在公网业务端口**：开启任何读写型运维端点时，**必须**配置 `management.server.port: 9090` 拆分独立内部管理端口，不经外部 Ingress 转发，并配合 Kubernetes `NetworkPolicy` 或内网运维网关做来源与身份管控。


