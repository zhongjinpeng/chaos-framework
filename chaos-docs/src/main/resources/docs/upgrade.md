# 升级指南

本文集中列出升级时需要动手的地方。行为变化的完整列表见仓库根目录 `CHANGELOG.md`。

## 4.3.x → 4.4.0

平台版本不变（Spring Boot 4.2、Spring Cloud 2026.0）。4.4.0 把一批默认值改成了安全默认，升级前按下面三部分逐项核对：
"安全默认值与生产检查"里的每一项都可能让原本能启动、能访问的服务行为变化；每项后面是适配或恢复旧行为的办法。
完整的行为变化见 `CHANGELOG.md` 的「安全加固与默认值变更（升级前必读）」。

### 升级前检查清单

1. 用到 `RedisTemplate<String, Object>` / `@Cacheable` 存业务对象：登记 `chaos.redis.serializer.allowed-packages`。
2. 有 `sys_` 前缀的表：确认它们是否应该按租户隔离，否则显式配置 `ignore-table-prefixes` / `ignore-tables`。
3. 生产 profile 名称不是 `prod` / `production` / `prd`：确认会被按生产对待后生产安全检查能通过。
4. 业务里有名为 `admin` 的角色并依赖它跳过权限判断：显式配置 `chaos.security.access.admin-roles: [admin]`（网关同理）。
5. MQ 消费者里用到租户 / 用户上下文：配置 `chaos.mq.context-signature.secret` 或 `chaos.mq.consumer.trusted-topics`。
6. 用到 `DistributedJobRunner`：生产环境确认有 `DistributedLock`（引入 `chaos-redis-starter`）。
7. 服务间调用的目标是完整域名：登记 `chaos.cloud.feign.identity-header-hosts`。
8. 资源服务器（Servlet）生产环境：配置 JWT 的 `issuer-uri` 与 `audiences`。
9. 授权服务器：Redis JWK 配置加密密钥；`{bcrypt}` 客户端密钥确认是合法摘要。
10. 依赖限流"存储故障时放行"的：显式设置 `fail-open: true`。

### 安全默认值与生产检查

- **Redis 反序列化白名单收紧**：白名单外的类（包括嵌套在集合、白名单对象字段里的）一律拒绝。升级前把业务包登记到
  `chaos.redis.serializer.allowed-packages`，否则读取旧缓存会报反序列化失败。
- **多租户与数据权限默认不再忽略 `sys_` 前缀表**：`chaos.mybatis.tenant.ignore-table-prefixes`、
  `chaos.mybatis.data-scope.ignore-table-prefixes` 默认改为空。依赖旧默认值的应用显式配置 `[sys_]`，或把确实全局的表逐个写进 `ignore-tables`。
- **生产环境识别范围扩大**：激活的 profile 不在生产列表、也不在非生产列表（`dev`、`local`、`test`、`ci` 等，可用
  `chaos.production-safety.non-production-profiles` 追加）时按生产对待。没有激活任何 profile 时仍按非生产处理并告警；
  设置 `chaos.production-safety.require-explicit-environment=true` 后按生产对待。
- **生产模式下危险开关阻止启动**：`chaos.mybatis.tenant.missing-tenant-behavior=IGNORE`、
  `chaos.mybatis.data-scope.empty-condition-behavior=IGNORE`、`chaos.mybatis.tenant.enabled=false`、`chaos.tenant.fail-closed=false`、
  `chaos.security.token.jwt.revocation-fail-open=true`、`chaos.redis.tenant-isolation-enabled=false`。确有需要时在
  `chaos.production-safety.allowed-unsafe-defaults` 中具名放行：`mybatis-missing-tenant-ignore`、`mybatis-empty-data-scope-ignore`、
  `mybatis-tenant-disabled`、`tenant-fail-open`、`jwt-revocation-fail-open`、`redis-tenant-isolation-disabled`。
- **Servlet 资源服务器生产环境必须限定 JWT 签发方与受众**：缺少 `spring.security.oauth2.resourceserver.jwt.issuer-uri` 或
  `audiences` 阻止启动（放行名称 `jwt-issuer-audience-unrestricted`）。
- **授权服务器 Redis JWK 必须加密**：生产环境 `chaos.authorization.jwk.store-type=redis` 而没有
  `chaos.authorization.jwk.redis-encryption-key` 时阻止启动（放行名称 `plaintext-redis-jwk`）。
- **格式非法的 `{bcrypt}` 客户端密钥阻止授权服务器启动**：占位值没有替换、摘要里的 `$` 被 shell 展开时，此前表现为该客户端认证全部失败，
  现在启动即报错。重新生成摘要，并在 YAML / 环境变量里用单引号包住。
- **超级管理员角色默认值由 `admin` 改为 `platform:super-admin`**（`chaos.security.access.admin-roles`、
  `chaos.gateway.access.admin-roles`）：业务里自建的 `admin` 角色不再跳过权限判断。仍要使用 `admin` 时显式配置 `admin-roles: [admin]`。
  新增 `admin-tenant-ids`（为空时取 `chaos.tenant.platform-tenant-id`），配置后超级管理员角色只对这些租户的用户生效。
- **权限编码不能冒充角色或作用域**：以 `ROLE_`、`SCOPE_` 开头的权限编码不再转换成 Spring Security authority。
- **限流存储故障默认拒绝**：`chaos.web.rate-limit.fail-open`、`chaos.gateway.rate-limit.fail-open` 默认改为 `false`，Redis 不可用时
  被限流的接口返回 429。更看重可用性时设回 `true`，或按接口用 `@RateLimit(onError = ALLOW)`。
- **租户状态服务不可用返回 503**：先沿用最近一次成功读到的状态（`chaos.tenant.redis-status.stale-if-error-ttl`，默认 10 分钟），
  没有可沿用的值时返回 503 而不是 403；格式非法的租户标识返回 400。
- **同一事务内禁止切换租户物理路由**：事务已在一个库上取得连接后，`TenantContext.runAs` 切到另一个物理库的租户会抛出诊断异常。
  把 `runAs` 放到事务外，或让内层使用 `REQUIRES_NEW`。
- **新增时间由服务端生成**：插入时 `createdAt`、`updatedAt` 总是覆盖为当前时间；数据导入等场景设置
  `chaos.mybatis.preserve-insert-time=true`。`chaos.mybatis.id-generator.node-allocation=STATIC` 而没有配置节点号时启动失败。
- **审计查询必须带租户**：`JdbcAuditEventRepository.find` 在上下文和查询条件都没有租户时抛出 `FORBIDDEN`。跨租户查询调用
  `findAcrossTenants`；单租户应用设置 `chaos.audit.jdbc.query-tenant-required=false`。
- **审计脱敏范围扩大**：验证码、会话 ID、签名等整体打码，手机号、证件号、银行卡号保留前 3 后 4
  （`chaos.audit.sanitizer.mask-personal-identifiers=false` 关闭）。依赖审计属性原值做检索的报表需要调整。
- **入站 `tracestate` / `baggage` 只接受可信代理传入的值**：服务间直连且依赖 baggage 透传时，把对端网段加入
  `chaos.web.forwarding.trusted-proxies`，或设置 `chaos.web.forwarding.trust-baggage-headers=true`。
- **身份请求头只发给内网服务**：Feign 只对服务发现目标附加 `X-User-Id`、`X-Tenant-Id`；`ServiceRestClients` / `ServiceHttpClient`
  只发给不含 `.` 的主机名、`.svc` / `.svc.cluster.local` 域名、回环与私有网段 IP。其他内部地址（例如 `iam.corp.example.com`、
  `@FeignClient(url = ...)`）登记到 `chaos.cloud.feign.identity-header-hosts`；自行 `new` 出来的客户端调用
  `setIdentityHeaderTargets(IdentityHeaderTargets.withHosts(...))`。漏配的表现是对端拿不到租户，`missing-tenant-behavior=deny` 下 SQL 被拒绝。
- **`@Idempotent` 更严格**：WebFlux 上注解运行时生效（缺少请求头且 `requireKey = true` 返回 400，固定 `key` 直接生效）；
  Servlet 上带了格式非法的幂等 key（超长、含空白或非 ASCII）返回 400，不再当作没带。
- **Nacos 动态路由目标限定协议**：只接受 `lb`、`http`、`https`、`ws`、`wss`（`chaos.gateway.nacos-routes.allowed-uri-schemes`）。
- **对象存储**：上传内容嗅探默认开启，声明类型与文件头不符、或内容为 HTML / SVG / XML / 可执行文件而白名单未列出时拒绝
  （`chaos.storage.sniff-content-type=false` 关闭，生产模式下会告警）；预签名 PUT 默认关闭（`chaos.storage.presigned-put-enabled=true` 开启）；
  后端运行期错误统一为 `ObjectStorageException`，按 `IllegalStateException` / `UncheckedIOException` / `OSSException` 捕获的代码需要调整。
- `AttachmentResponses.inline` 对 HTML、SVG、XML 等降级为附件下载；`ExcelImportUploads.stage` 对空文件、缺文件名返回 400，超限返回 413。
- 授权服务器 Redis 存储的 JDK 反序列化白名单由 `java.**` 收窄为实际用到的包，自定义对象图用到其他 `java.*` 子包时会被拒绝。
- 未开启两级缓存时 `@Cacheable` 的 Redis key 增加租户段，升级后旧 key 不再命中，等待过期即可。
- 部署：示例 k8s 清单的 `chaos-platform-secrets` 拆成按服务的 5 个 Secret；发布到 Maven Central 的命令改为
  `-Pchaos-release,chaos-publish-central deploy`；`templates/addons/mq.yml` 默认开启 inbox（需要先建 inbox 表）。

### 行为与 API 变化


- **退出登录要同时提交 refresh token**：前端调用 `POST /api/v1/auth/logout` 时，除 `Authorization` 头外，以表单参数 `refresh_token`
  提交 refresh token（不要放在 URL 上）。只提交 access token 的旧调用仍可用，但 access token 过期后退出不会结束会话。
- **会话注册表索引格式变化**：Redis 索引由 SET 改为带过期时间的 ZSET，旧索引自动合并，无需迁移。
  滚动升级期间旧版本实例查不到新实例登记的会话，按用户或租户强制下线请在全部实例升级后执行。
- **outbox 消息、JDBC 流程变量与 `RedisJsonOperations` 改为保存原值**：此前 `@Sensitive` 字段写入的是掩码，且无法恢复；升级后以明文保存，
  需要密文的字段请自行加密。大 `Long` 改为以数字写入，直接读取这些 JSON 的非 Java 消费方请确认能处理超过 2^53 的整数。
- **Excel 导出超过 15 位有效数字的数值改为文本单元格**：依赖这些列求和或按数字读取的模板、脚本需要调整。
- **客户端密钥按 RFC 6749 编码后发送**：影响服务令牌申请与 introspection。chaos 授权服务器无需改动；对接第三方授权服务器且密钥含特殊字符时，
  请确认对方会按规范解码。
- 自行配置过 `chaos.authorization.rate-limit.login.grant-types` 的项目，使用两步验证或外部身份登录时需手工加入 `mfa`、`external`。
- **`chaos doctor` 新增 Spring JDBC 检查**：在 CI 中运行 `chaos doctor` 且业务代码使用 `JdbcTemplate` / `JdbcClient` 的项目会失败，
  请改用 MyBatis Mapper，或在类上标注 `@SuppressWarnings("chaos-jdbc")` 并写明原因。
- **`mail` 通知渠道改为每个接收方单独一封**：此前多个接收方放在同一封的“收件人”里，彼此能看到地址。依赖多人同一封邮件的场景需要自行发送。
  邮件失败的 `NotificationException` 消息不再包含 SMTP 原文，需要时查看 `getCause()`。
- **`NotificationService.sendAsync` 的默认线程**：容器中有多个执行器且没有主执行器时，不再使用 JVM 公共线程池，改用 `applicationTaskExecutor` 或虚拟线程。
- 自定义 `ChatMemory` 实现需要覆盖 `claimToolCall` / `releaseToolCall`，才能防止同一工具调用被并发确认多次。
- **MQ 消费端默认不再还原消息头里的租户与用户**：此前 `chaos.mq.consumer.trusted-topics` 为空表示全部 topic 受信，现在表示不信任任何 topic。
  需要在消费逻辑里使用租户 / 用户上下文的服务，二选一：收发双方配置同一个 `chaos.mq.context-signature.secret`（至少 32 字节，推荐），
  或在消费方把内部 topic 列入 `chaos.mq.consumer.trusted-topics`。过渡期可配置 `trusted-topics: ["*"]` 恢复旧行为。
  直接 `new ContextRestoringMessageConsumer(delegate)` / `new ReliableMessageConsumerFactory(...)` 不传信任策略的代码同样变为不还原，
  需显式传入 `ContextHeaderTrustPolicy`。只发布不消费的服务不受影响。详见 [chaos-mq 的信任边界](modules/chaos-mq.md#消费端)。
- **运维端点的清理保留期下限**：`DELETE /actuator/chaosMqOutboxOps` 的 `olderThan` 不得小于 `chaos.mq.outbox.ops-endpoint.min-retention`（默认 `PT1H`），
  `/actuator/chaosProcessOps` 的清理不得小于 `chaos.process.ops-endpoint.min-retention`（默认 `P1D`），低于下限返回 400。调用脚本里用了更小值的需调整参数或配置。
- **生产模式下没有分布式锁的定时任务拒绝启动**：有 Bean 注入了 `DistributedJobRunner` 而容器里没有 `DistributedLock` 时，多实例会重复执行任务。
  引入 `chaos-redis-starter`；确认只部署单实例时用 `chaos.production-safety.allowed-unsafe-defaults=local-job-runner` 放行。
- **`FileTaskService.find` / `openResult` 不再返回没有提交人的任务**：定时任务等无登录用户场景提交的任务，改用 `findInternal(taskId)` / `openResultInternal(taskId)`
  读取（仍按当前租户隔离），这两个方法不要直接暴露给终端用户接口。
- **RocketMQ 发布结果**：`FLUSH_SLAVE_TIMEOUT`、`SLAVE_NOT_AVAILABLE` 视为已发送（消息已写入主节点），不再抛异常重试。
- **`NotificationService.sendAsync` 有并发上限**：默认 64 个并发、1024 个排队，超出后返回的 future 以 `NotificationRejectedException` 失败。
  批量异步发送量大的服务调大 `chaos.service.notify.async-max-concurrency` / `async-queue-capacity`，或改用 `sendReliably`。
- **授权码换出的令牌进入会话索引并写登录审计**：使用 `authorization_code` 的授权服务器，升级后这些令牌会出现在在线会话列表里，
  按用户或租户强制下线会一并撤销；每次换令牌多一条 `auth.login.success` 审计。会话索引不可用时换令牌失败（此前不受影响）。
  升级前签发的授权码令牌不会补登记，最迟在刷新或到期后进入索引或失效。其余授权码 / OIDC 能力默认关闭，
  见 [授权码流程、OIDC 与单点登录](modules/chaos-authorization.md#授权码流程oidc-与单点登录440)。
- **自定义代码模板中的 `{{#名称}}`、`{{^名称}}`、`{{/名称}}` 现在是区块语法**，此前按普通文本输出；模板里恰好有这种文本的需要改写。

## 4.2.x → 4.3.0

平台版本不变（Spring Boot 4.2、Spring Cloud 2026.0）。DDD 架构断言的命名规则有不兼容变化，使用 `DddArchitectureAssertions` 的项目需要重命名：

| 原来 | 现在 |
| --- | --- |
| 读端口 `application/port/*QueryRepository` | `application/port/*Queries` |
| 读端口实现 `infrastructure/persistence/repository/*QueryRepositoryImpl` | `infrastructure/persistence/query/*QueriesImpl` |
| 其他出站端口 `application/port/*Port` | 按职责命名，不加 `Port` 后缀（如 `OrderPlacement`、`SessionRevoker`） |
| 门面实现 `application/service/*FacadeImpl` | `interfaces/facade/*FacadeImpl` |

- 自定义 codegen 模板目录：`ddd/QueryRepository.java.tpl`、`ddd/QueryRepositoryImpl.java.tpl` 改名为 `ddd/Queries.java.tpl`、`ddd/QueriesImpl.java.tpl`。
- **短信验证码内存存储在生产模式下拒绝启动**：短信实际在用（客户端声明 `sms_code`、开启发码端点或注册了 `SmsSender`）且没有 Redis 的授权服务器，
  升级后生产启动失败。引入 `chaos-redis-starter`（自动使用 `RedisSmsCodeStore`）；单实例部署确需保留时配置
  `chaos.production-safety.allowed-unsafe-defaults: in-memory-sms-code-store`。
- `chaos.authorization.sms.enabled` 废弃：短信验证码服务与 password 一样始终注册，客户端 grant-types 声明 `sms_code` 即可使用，可删除该配置。
  开启了 `sms.send-endpoint-enabled` 的项目必须注册 `SmsSender`（此前缺少时在请求时报错，现在启动时报错）。
- 新增邮箱验证码登录，与 password 一样由客户端 grant-types 决定是否使用，没有客户端声明 `email_code` 的项目不受影响。启用步骤：
  1. 给需要的客户端加授权类型：`chaos.authorization.client.registrations.<id>.grant-types` 加入 `email_code`；
  2. 在 `ChaosAuthorizationUserService` 中覆盖 `loadByEmail(tenant, email)`（入参邮箱已转小写）；
  3. 使用内置发码接口时：引入 `spring-boot-starter-mail` 并配置 `spring.mail.*`（密码用环境变量注入）或注册自己的 `EmailSender`，
     开启图形验证码 `chaos.authorization.captcha.enabled=true`（需要 Redis）；发码接口 `POST /api/v1/auth/email/send` 随邮箱登录默认注册，
     不需要单独开关，发件人默认取 `spring.mail.username`；
  4. 发码接口要求客户端认证（与令牌端点相同的 `client_id` / `client_secret`），由业务系统后端调用，并用 `user_ip` 传入终端用户 IP；
     需要按客户端区分时配置 `registrations.<id>.email.{require-captcha,from,subject,text-template}`；
  5. 生产环境需要 Redis 存储邮箱验证码（引入 `chaos-redis-starter`）。
- 短信发码接口新增客户端认证（可选）与 `chaos.authorization.sms.allow-anonymous-send`（默认 `true`，行为不变）。
  调用方都改为带客户端凭据后，建议设为 `false`。
- 显式配置了 `chaos.authorization.rate-limit.login.grant-types` 的项目，如需对 `email_code` 限流请自行加上。

## 4.1.x → 4.2.0

兼容升级：平台版本不变（Spring Boot 4.2、Spring Cloud 2026.0），没有框架 API 变化；Servlet 栈大 Long 的默认 JSON 输出有变化。

- **Servlet 服务的大 Long 改为字符串输出**：`chaos.web.safe-long-serialization` 默认值由 `false` 改为 `true`，与 WebFlux 一致。
  使用雪花 ID 的接口，`id` 等字段在响应里从数字变为字符串（如 `"1869000000000000000"`），数据库与 Java 代码不受影响。
  - 前端：把这类 ID 当作字符串处理，不做 `Number()`/`parseInt` 或运算，回传时原样传字符串（服务端 Jackson 可把字符串读回 `Long`）。
  - 暂时不能改前端的项目：配置 `chaos.web.safe-long-serialization: false` 保持旧行为。
  - 自增 ID、数量、金额等小于 2^53 的数值仍输出为数字，不受影响。

## 4.0.x → 4.1.0（新增 chaos-ai）

兼容升级：平台版本不变（Spring Boot 4.2、Spring Cloud 2026.0），没有不兼容的框架 API 变化，改版本号即可。

- 新增 `chaos-ai` 与 `chaos-ai-starter`（对话模型、Claude 与 OpenAI 兼容适配、回退、配额、脱敏、对话助手与 `@AiTool`），
  不引入就没有任何影响。详见 [chaos-ai](modules/chaos-ai.md)。
- `chaos-web` / `chaos-web-reactive` 新增可选依赖 `chaos-ai`（`AssistantSse` / `AssistantFlux`），不会传递到业务项目。
- chaos-core 文案包新增 `AI_*` 错误码文案；如果业务项目的测试校验了"文案包没有多余 key"，把 `AiErrorCode` 加入引用列表。

## 3.0.x → 4.0.0（Spring Boot 4.2）

4.0 把底座从 Spring Boot 3.5（2026-06-30 结束开源支持）升级到 **Spring Boot 4.2 / Spring Framework 7.1 / Spring Security 7.2 /
Spring Cloud 2026.0 / Jackson 3**。`chaos.*` 配置键没有变化，需要改动的是业务代码与依赖。先按 Spring Boot 官方
《Spring Boot 4.0 Migration Guide》处理 Boot 本身的变化，再看下面与框架相关的部分。

### 依赖

| 3.0.x | 4.0.0 |
| --- | --- |
| `spring-boot-starter-web` | `spring-boot-starter-webmvc` |
| `spring-boot-starter-aop` | `spring-boot-starter-aspectj` |
| `spring-boot-starter-oauth2-resource-server` / `-authorization-server` / `-client` | `spring-boot-starter-security-oauth2-*` |
| `mybatis-plus-spring-boot3-starter` | `mybatis-plus-spring-boot4-starter`（`MybatisSqlSessionFactoryBean` 移到 `com.baomidou.mybatisplus.spring`） |
| `com.fasterxml.jackson.core:jackson-databind`、`jackson-datatype-jsr310` | `tools.jackson.core:jackson-databind`（Java 时间类型已内置） |
| `org.testcontainers:mysql` 等模块 | `org.testcontainers:testcontainers-mysql`（Testcontainers 2） |
| Redisson 3.x | Redisson 4.x（`RScript.ReturnType.INTEGER` → `LONG`，`MULTI` → `LIST`） |

测试依赖按用到的测试切片补齐：`@AutoConfigureMockMvc` 需要 `spring-boot-starter-webmvc-test`，`@AutoConfigureWebTestClient`
需要 `spring-boot-starter-webflux-test`；`TestRestTemplate` 已过时，改用 `RestTestClient`（`spring-boot-resttestclient`，
测试类加 `@AutoConfigureRestTestClient`）。

### 不兼容的框架 API

Spring Framework 7.1 把 `RestTemplate` / `RestTemplateBuilder` 标记为将删除，框架借 4.0.0 主版本统一迁到 `RestClient`：

| 3.x | 4.0.0 |
| --- | --- |
| `new ServiceHttpClients(RestTemplateBuilder)` | `new ServiceHttpClients(RestClient.Builder)`（通常注入 Boot 的 `RestClient.Builder`） |
| `RestTemplate ServiceHttpClients.forTimeouts(...)` | `RestClient ServiceHttpClients.forTimeouts(...)` |
| `ServiceHttpClient` 子类构造器参数 `RestTemplate` | `RestClient`（传 `forTimeouts(...)` 的返回值） |
| `ChaosContainers.mysql()` / `postgresql()` 返回 `org.testcontainers.containers.*Container<?>` | 返回 `org.testcontainers.mysql.MySQLContainer` / `org.testcontainers.postgresql.PostgreSQLContainer`（非泛型） |

自定义的 `RestTemplateCustomizer` 不再作用于框架客户端，请改为 `RestClientCustomizer`。业务自己的代码也建议顺带处理：
`org.springframework.lang.Nullable` → `org.jspecify.annotations.Nullable`；Jackson 3 `JsonNode#asText()` / `textValue()` / `isTextual()`
→ `asString()` / `stringValue()` / `isString()`；Spring Kafka `JsonSerializer` → `JacksonJsonSerializer`（框架仍能识别旧序列化器）。

### Jackson 3

- 包名从 `com.fasterxml.jackson.{core,databind}` 改为 `tools.jackson.{core,databind}`；注解仍在 `com.fasterxml.jackson.annotation`，不用改。
- `ObjectMapper` 不可变：`registerModule` / `configure` / `copy()` 改为 `JsonMapper.builder()...build()` 或 `mapper.rebuild()...build()`。
- `JsonProcessingException` → `JacksonException`（非受检异常）；`JsonSerializer` / `JsonDeserializer` → `ValueSerializer` / `ValueDeserializer`；
  `SerializerProvider` → `SerializationContext`。
- 定制 Spring 的映射器：`Jackson2ObjectMapperBuilderCustomizer` → `JsonMapperBuilderCustomizer`（`org.springframework.boot.jackson.autoconfigure`）。
- 框架行为不变：`@Sensitive` 脱敏、大 `Long` 转字符串、`@Dict` Label、ISO 日期输出、Redis `@class` 类型白名单都照旧生效。
- 需要确认的 Jackson 3 默认值变化：属性默认按字母序输出（`MapperFeature.SORT_PROPERTIES_ALPHABETICALLY`），
  请求体里给基本类型字段传 `null` 会被拒绝（`FAIL_ON_NULL_FOR_PRIMITIVES`），没有属性的对象会序列化成 `{}` 而不再报错
  （`FAIL_ON_EMPTY_BEANS`）。依赖字段顺序或宽松解析的调用方需要在联调时确认。框架解析下游 `Result` 信封时仍允许缺少 `timestamp`。
- Redisson：Boot 4 下生效的自动配置类是 `org.redisson.spring.starter.RedissonAutoConfigurationV4`。业务配置或测试里
  `spring.autoconfigure.exclude` 写的 `RedissonAutoConfigurationV2` 不再起作用，请改成 `V4`。
- 测试：`@SpringBootTest` 不再自动注册 `WebTestClient` / `RestTestClient`，需要加 `@AutoConfigureWebTestClient`
  （`spring-boot-starter-webflux-test`）或 `@AutoConfigureRestTestClient`（`spring-boot-resttestclient`）。
- HTTP 状态：Spring Framework 7 把 413/422 改名为 `CONTENT_TOO_LARGE` / `UNPROCESSABLE_CONTENT`，`HttpStatus.valueOf(413)` 返回新常量，
  与旧常量 `==` / `equals` 比较不再相等，业务代码请改为比较 `value()`。框架对外的错误码保持不变（`COMMON_PAYLOAD_TOO_LARGE`、`COMMON_UNPROCESSABLE_ENTITY`）。

### 框架 API 变化

- `DictJackson2JsonEncoder` 更名为 `DictJacksonJsonEncoder`，构造参数由 `ObjectMapper` 改为 `JsonMapper`。
- 框架组件（`ServiceHttpClient`、`JdbcProcessStore`、`JdbcOutboxMessageRepository`、`SafeJacksonRedisSerializer` 等）的 `ObjectMapper`
  参数类型变为 Jackson 3 的 `tools.jackson.databind.ObjectMapper`。
- `chaos.web.max-string-length` 改为通过流工厂设置，并保留 `spring.jackson.factory.constraints.read.*` 的其它取值。
- `JacksonCustomizer` 改为实现 `JsonMapperBuilderCustomizer`，`customize(Jackson2ObjectMapperBuilder)` 变为 `customize(JsonMapper.Builder)`；
  继承它的业务类需要同步修改。
- `ChaosRuntimeHealthIndicator`、`OutboxHealthIndicator` 的 `health()` 返回 Boot 4 的 `org.springframework.boot.health.contributor.Health`。
- Kafka 发布端同时识别 Spring Kafka 的 `JacksonJsonSerializer`（Jackson 3）与已废弃的 `JsonSerializer`（Jackson 2）。

### 已知限制

- Spring Cloud Alibaba 尚无面向 Boot 4.2 的版本，暂用面向 Boot 4.0 的 `2025.1.0.0`（只用到 Nacos 发现/配置）。使用 Nacos 的服务请在预发环境验证注册与配置刷新。

## 2.0.x → 3.0.0 配置迁移

授权服务器的 JWK 存储配置只保留 `chaos.authorization.jwk.*`。2.0.x 中 `chaos.authorization.jwt.{store-type,redis-key,cache-ttl}`
与 `chaos.authorization.jwk.*` 的同名键同义（`jwt.*` 优先），而加密密钥 `redis-encryption-key` 和迁移开关 `redis-encryption-migrate`
只在 `jwk.*` 下。旧键与 2.0.0 一样在启动时报错，`scripts/migrate-config.py` 可以直接改写。

| 旧键 | 新键 |
| --- | --- |
| `chaos.authorization.jwt.store-type` | `chaos.authorization.jwk.store-type` |
| `chaos.authorization.jwt.redis-key` | `chaos.authorization.jwk.redis-key` |
| `chaos.authorization.jwt.cache-ttl` | `chaos.authorization.jwk.cache-ttl` |
| `chaos.authorization.jwt` | 删除。JWK 存储配置统一为 `chaos.authorization.jwk.*` |

**同时配置了两组键时**：2.0.x 以 `jwt.*` 为准。迁移脚本遇到目标键已存在会保留 `jwk.*` 的值并输出 `WARN`，请确认保留的
`redis-key` 与线上 Redis 中实际使用的 key 一致，否则授权服务器会生成新的签名密钥，已签发的令牌全部验签失败。

Java API：`ChaosAuthorizationProperties` 删除了 `Jwt` 内部类与 `getJwt()` / `setJwt()`，改用 `getJwk()`。

### 需要确认的行为变化

以下变化不需要改配置也会生效，升级前逐条确认对业务的影响（完整列表见 `CHANGELOG.md`）。

**数据库**

- 流程引擎：已有库手工补建索引（引擎不自动建表），否则待办查询退化为全表扫描：

  ```sql
  -- MySQL
  ALTER TABLE chaos_process_task ADD KEY chaos_process_task_tenant_status_ix (tenant_id, status, created_at);
  -- PostgreSQL / H2
  CREATE INDEX IF NOT EXISTS chaos_process_task_tenant_status_ix ON chaos_process_task (tenant_id, status, created_at);
  ```

**多租户与数据**

- `chaos-mybatis`：`DATABASE` / `SCHEMA` 租户只有在 `routing-enabled=true`、解析出路由键且没有显式切到其他数据源（`@DataSourceRoute`）时才跳过 `tenant_id` 条件。此前未开路由时会在共享库上去掉租户条件；`@DataSourceRoute` 访问的共享库表现在会被追加租户条件，需要有租户列或加入 `ignore-tables`。
- `chaos-mybatis`：新增租户列写入校验（`chaos.mybatis.tenant.column-guard-enabled`，默认 `true`）。有当前租户时，INSERT / UPDATE 写入的 `tenant_id` 不等于当前租户即返回 403，`setSql` 更新租户列同样拒绝。平台开通租户、数据迁移等跨租户写入用 `@InterceptorIgnore(tenantLine = "true")` 放行。见 [chaos-mybatis](modules/chaos-mybatis.md#租户列写入校验tenantcolumnguardinnerinterceptor)。
- 字段加密：生产模式下 `plaintext-fallback=true`、或 `blind-index-key` 与数据密钥相同会拒绝启动（放行名称 `mybatis-encryption-plaintext-fallback`、`mybatis-encryption-shared-blind-index-key`）。新增的 v2 列绑定密文只在显式使用 `EncryptedStringTypeHandler` 子类时启用，**低于 3.0.0 的实例无法读取 v2 密文**，启用后不能回滚。见 [字段加密](capabilities/field-encryption.md#密文格式)。

**流程与 Saga**

- 没有候选用户和候选角色的单人用户任务在注册流程定义时即被拒绝（启动失败）；运行中遇到存量无候选人任务时任何人都不能领取（`PROCESS_TASK_FORBIDDEN`）。
- `saga.store=jdbc` 时 Saga 状态在独立事务（`REQUIRES_NEW`）中写入，业务事务回滚后进度仍保留并会被崩溃恢复处理；容器中有多个事务管理器时记录 WARN 并退回原行为。

**消息**

- Kafka 消费：缺少 `message-id` 头时，幂等键由 record key 改为 `kafka:<topic>-<partition>@<offset>`；依赖 record key 去重的消费者需改为发送 `message-id` 头。
- 挂载 Chaos 拦截器的 Kafka 容器设置 `interceptBeforeTx=false`，拦截器异常在事务内回滚并重投。

**认证与授权服务器**

- 登录锁定 key 改为 `t:<tenant>:<user>` 与 `a:<user>`，**升级后现有失败计数与锁定状态重置**。
- 刷新令牌成功后，被替换的旧 access token 写入撤销黑名单；`reuse-refresh-tokens=false` 时同一 refresh token 的并发刷新只放行一个，其余返回 `invalid_grant`。自定义 `RefreshTokenTombstoneStore` 可实现新增的默认方法 `tryClaim` / `releaseClaim`。
- JWK 两阶段轮换：`rotate()` 先发布新公钥，经 `chaos.authorization.jwk.rotation-activation-delay`（默认 `cache-ttl + 30s`）后才用于签名，启用后旧密钥的私钥被移除、只保留公钥验签。执行轮换前所有授权服务器实例必须已升级到 3.0.0。
- Servlet 资源服务拒绝不带 `exp` 的 JWT（与网关、WebFlux 一致）；WebFlux 只有令牌本身无效才返回 401，JWKS 拉取失败等返回 503。
- 网关：匿名请求自选的租户不再满足灰度规则与 ABAC 策略中的租户条件；opaque 无效 token 负缓存 10 秒；`Bearer` 前缀大小写不敏感。
- API 签名：验签时基础设施异常返回 503（此前 500）；签名的 PUT/PATCH/DELETE 表单现在可以通过验签。

**Web**

- WebFlux 限流 key 改为"用户（或 IP）+ 处理方法"，`/orders/1` 与 `/orders/2` 共用一个桶，按路径分桶的限流额度需要重新评估；拒绝指标 `dimension` 由 `ip-path` 改为 `user` / `ip`，按旧标签写的告警需要调整。
- 幂等请求体指纹覆盖完整请求体，开启 `include-payload-digest` 时请求体超过 `chaos.web.idempotent.max-payload-digest-size`（默认 `1MB`）返回 413。
- 参数校验失败的 `field` 只返回叶子字段名（如 `create.arg0.name` → `name`），前端按完整路径匹配字段的需要调整。
- 客户端断开连接只记 DEBUG，不再按 500 记 ERROR；按 ERROR 日志统计客户端断开的监控会归零。
- 存储：允许列表为空时也拒绝 HTML、SVG、XML、JS 等可执行内容类型；MinIO / OSS 预签名下载默认带 `Content-Disposition: attachment`，需要内联预览时设置 `chaos.storage.presigned-attachment=false`。

**指标与告警**

- `chaos.security.introspection.cache` 新增 outcome `negative-hit`，`miss` 只在实际远程内省时计数；`chaos.mq.outbox.dispatched` 新增 `released`；`chaos.file.tasks` 新增 `rolled_back`、`abandoned`、`skipped`；`chaos.push.dropped` 新增 `stalled`；`chaos.process.saga.recoveries` 的 `attempts_exhausted`、`context_undecodable` 表示已转人工。使用 `deploy/observability/` 告警规则的项目请同步更新。

**Python `chaos-tracing`**

- 中间件与 gRPC 服务端拦截器默认不再采信入站的 `x-tenant-id` / `x-user-id` / `x-gray-tag`。服务只能经网关或可信服务访问时，设置 `trust_identity_headers=True` / `trust_gray_header=True` 恢复原行为。
- `baggage` / `tracestate` 含非 ASCII 字符时整段丢弃；`with_baggage_entry` 拒绝非 ASCII 值，超过 W3C 上限（64 条、8192 字节）时抛 `ValueError`。

## 1.0.x → 2.0.0 配置迁移

2.0.0 精简了配置：同一件事只保留一个键，Spring Boot 已有标准键的直接使用标准键（`spring.security.oauth2.resourceserver.*`），
Servlet、WebFlux 与网关共用同名键。**旧键不再兼容**：启动时只要 Environment 中还有下表中的旧键（含 `audiences[0]` 这类
列表 / Map 子键与 `CHAOS_..._...` 环境变量写法），就抛出 `ChaosDiagnosticException` 并逐条列出“旧键 → 新键”或删除说明。

### 迁移步骤

1. 用脚本改写配置文件（先 `--dry-run` 看改动；支持 `application*.yml` / `*.yaml` / `*.properties`，传目录时递归查找，跳过 `target`）：

   ```bash
   python3 scripts/migrate-config.py --dry-run src/main/resources
   python3 scripts/migrate-config.py src/main/resources
   ```

   脚本读取与启动检查相同的映射表 `chaos-autoconfigure/src/main/resources/META-INF/chaos/renamed-properties.properties`：
   改名的键连同注释和子键一起移动，目标键已存在时保留已有值并输出 `WARN`；删除的键输出 `WARN` 和替代方式；
   授权服务器配额的 `limit` / `window` 合并成一行（只配了一半时另一半取 1.0.x 默认值）；授权服务器的 `allow-*` 放行开关为 `true`
   时写进 `chaos.production-safety.allowed-unsafe-defaults`。
2. 配置中心（Nacos 等）、Kubernetes ConfigMap、环境变量、启动参数里的旧键脚本覆盖不到，按下表手工修改。
3. 启动一次：仍有旧键时启动失败，报错里列出每个旧键的来源（文件或属性源）。

### 需要确认的行为变化

- **WebFlux 资源服务默认开启鉴权**：`chaos.security.enabled` 由 Servlet、WebFlux 与网关共用，默认 `true`。此前
  `chaos.web.reactive.security.enabled` 默认 `false`，升级后未配置 `spring.security.oauth2.resourceserver.jwt.jwk-set-uri`
  （或 opaque 的 `introspection-uri`）的响应式服务会启动失败；不需要鉴权的服务显式设置 `chaos.security.enabled=false`。
- **网关不再有“只检查 Authorization 头、不验签”模式**（原 `chaos.gateway.jwt.validation-enabled=false`）。由下游服务验签的部署改为
  在网关设置 `chaos.security.enabled=false`：网关不再要求请求携带 token，客户端传入的 `X-Tenant-Id` 按匿名请求的规则处理，
  下游服务必须按 token 中的租户校验。
- **熔断参数只有一套**：Feign、`ServiceRestClients`、`@LoadBalanced WebClient` 与网关都读 `chaos.resilience.*`；按服务覆盖用
  `chaos.resilience.services.<服务名>.*`，网关按路由覆盖用 `chaos.gateway.resilience.rules`（只写需要覆盖的参数）。
  原来网关和 WebClient 各自配置的默认值请合并到 `chaos.resilience.*` 后再按服务 / 路由覆盖。
- **生产安全放行统一**：授权服务器的检查也读 `chaos.production-safety.*`；逐项放行写放行名称（违规信息末尾括号中给出，如
  `generated-jwk`、`in-memory-rate-limiter`）到 `chaos.production-safety.allowed-unsafe-defaults`。
- **诊断开关合并**：`chaos.diagnostics.enabled=false` 同时关闭启动报告、运行栈混用检查和 outbox 建表检查；旧键检查和
  `/actuator/health` 的 `chaosRuntime` 组件不受影响。
- **Servlet 资源服务的 `clock-skew`**：`chaos.security.token.jwt.clock-skew` 只作用于网关和 WebFlux 自建的解码器；Servlet 服务的
  `JwtDecoder` 由 Spring Boot 创建，使用 Spring Security 默认的 60 秒。

### 对照表（169 条）

“删除”的键没有新键，按说明处理；整组规则（如 `chaos.gateway.jwt`）只匹配表中没有逐条列出的子键。

#### 1. Web 通用能力：Servlet 与 WebFlux 共用 chaos.web.*

| 1.0.x 旧键 | 2.0.0 新键 / 处理方式 |
| --- | --- |
| `chaos.web.reactive.enabled` | 删除。引入 chaos-cloud-reactive-starter 即启用 WebFlux 治理；不需要时移除依赖 |
| `chaos.web.reactive.response-wrap-enabled` | `chaos.web.response-wrap-enabled` |
| `chaos.web.reactive.response-wrap-exclude-paths` | `chaos.web.response-wrap-exclude-paths` |
| `chaos.web.reactive.trace-enabled` | `chaos.web.trace-enabled` |
| `chaos.web.reactive.request-timing-enabled` | `chaos.web.request-timing-enabled` |
| `chaos.web.reactive.xss-enabled` | `chaos.web.xss-enabled` |
| `chaos.web.reactive.xss-mode` | `chaos.web.xss-mode` |
| `chaos.web.reactive.jackson.long-to-string` | `chaos.web.safe-long-serialization` |
| `chaos.web.reactive.jackson` | 删除。大 Long 序列化开关改为 chaos.web.safe-long-serialization |
| `chaos.web.reactive.dict.enabled` | `chaos.web.dict.enabled` |
| `chaos.web.reactive.dict.endpoint-enabled` | `chaos.web.dict.endpoint-enabled` |
| `chaos.web.reactive.dict.enums` | `chaos.web.dict.enums` |
| `chaos.web.reactive.forwarding.trusted-proxies` | `chaos.web.forwarding.trusted-proxies` |
| `chaos.web.reactive.forwarding.trust-identity-headers` | `chaos.web.forwarding.trust-identity-headers` |
| `chaos.web.reactive.forwarding.trust-gray-header` | `chaos.web.forwarding.trust-gray-header` |
| `chaos.web.reactive.push.enabled` | `chaos.web.push.enabled` |
| `chaos.web.reactive.push.connection-timeout` | `chaos.web.push.connection-timeout` |
| `chaos.web.reactive.push.heartbeat-interval` | `chaos.web.push.heartbeat-interval` |
| `chaos.web.reactive.push.max-connections-per-user` | `chaos.web.push.max-connections-per-user` |
| `chaos.web.reactive.push.max-total-connections` | `chaos.web.push.max-total-connections` |
| `chaos.web.reactive.push.ticket-ttl` | `chaos.web.push.ticket-ttl` |
| `chaos.web.reactive.rate-limit.enabled` | `chaos.web.rate-limit.enabled` |
| `chaos.web.reactive.rate-limit.default-permits-per-second` | `chaos.web.rate-limit.default-permits-per-second` |
| `chaos.web.reactive.rate-limit.fail-open` | `chaos.web.rate-limit.fail-open` |
| `chaos.web.reactive.rate-limit.max-local-keys` | `chaos.web.rate-limit.max-local-keys` |
| `chaos.web.reactive.rate-limit.key-prefix` | `chaos.web.rate-limit.key-prefix` |
| `chaos.web.reactive.rate-limit.skip-paths` | `chaos.web.rate-limit.exclude-paths` |
| `chaos.web.reactive.idempotent.enabled` | `chaos.web.idempotent.enabled` |
| `chaos.web.reactive.idempotent.header-name` | `chaos.web.idempotent.header-name` |
| `chaos.web.reactive.idempotent.ttl` | `chaos.web.idempotent.ttl` |
| `chaos.web.reactive.idempotent.max-local-keys` | `chaos.web.idempotent.max-local-keys` |
| `chaos.web.reactive.idempotent.methods` | `chaos.web.idempotent.methods` |
| `chaos.web.reactive.idempotent.key-prefix` | `chaos.web.idempotent.key-prefix` |
| `chaos.web.reactive.idempotent.include-payload-digest` | `chaos.web.idempotent.include-payload-digest` |
| `chaos.web.reactive.idempotent.replay.enabled` | `chaos.web.idempotent.replay.enabled` |
| `chaos.web.reactive.idempotent.replay.max-body-size` | `chaos.web.idempotent.replay.max-body-size` |
| `chaos.web.reactive.idempotent.replay.stored-headers` | `chaos.web.idempotent.replay.stored-headers` |
| `chaos.web.reactive.idempotent.replay.max-local-records` | `chaos.web.idempotent.replay.max-local-records` |
| `chaos.web.reactive.api-signature.enabled` | `chaos.security.api-signature.enabled` |
| `chaos.web.reactive.api-signature.paths` | `chaos.security.api-signature.paths` |
| `chaos.web.reactive.api-signature.window` | `chaos.security.api-signature.window` |
| `chaos.web.reactive.api-signature.max-body-bytes` | `chaos.security.api-signature.max-body-bytes` |
| `chaos.web.reactive.api-signature.clients` | `chaos.security.api-signature.clients` |
| `chaos.web.reactive.client.enabled` | 删除。WebClient 链路透传与熔断过滤器始终装配；需要定制时注册同名 Bean 覆盖 |
| `chaos.web.reactive.client.load-balanced-enabled` | `chaos.cloud.web-client.load-balanced` |
| `chaos.web.reactive.client.service-token.mode` | `chaos.cloud.service-token.mode` |
| `chaos.web.reactive.client.service-token.auth-server-url` | `chaos.cloud.service-token.auth-server-url` |
| `chaos.web.reactive.client.service-token.client-id` | `chaos.cloud.service-token.client-id` |
| `chaos.web.reactive.client.service-token.client-secret` | `chaos.cloud.service-token.client-secret` |
| `chaos.web.reactive.client.service-token.scope` | `chaos.cloud.service-token.scope` |
| `chaos.gateway.request-timing-enabled` | `chaos.web.request-timing-enabled` |
| `chaos.gateway.trusted-proxies` | `chaos.web.forwarding.trusted-proxies` |
| `chaos.authorization.trusted-proxies` | `chaos.web.forwarding.trusted-proxies` |
| `chaos.tenant.servlet-filter.enabled` | `chaos.tenant.filter.enabled` |
| `chaos.tenant.servlet-filter.exclude-paths` | `chaos.tenant.filter.exclude-paths` |
| `chaos.tenant.reactive-filter.enabled` | `chaos.tenant.filter.enabled` |
| `chaos.tenant.reactive-filter.exclude-paths` | `chaos.tenant.filter.exclude-paths` |

#### 2. 令牌校验：Servlet / WebFlux / 网关统一

| 1.0.x 旧键 | 2.0.0 新键 / 处理方式 |
| --- | --- |
| `chaos.web.reactive.security.enabled` | `chaos.security.enabled` |
| `chaos.gateway.auth-enabled` | `chaos.security.enabled` |
| `chaos.web.reactive.security.permit-all` | `chaos.security.permit-all` |
| `chaos.gateway.token.type` | `chaos.security.token.type` |
| `chaos.web.reactive.security.token-type` | `chaos.security.token.type` |
| `chaos.security.jwt.revocation-check-enabled` | `chaos.security.token.jwt.revocation-check-enabled` |
| `chaos.security.jwt.revocation-fail-open` | `chaos.security.token.jwt.revocation-fail-open` |
| `chaos.gateway.jwt.revocation-check-enabled` | `chaos.security.token.jwt.revocation-check-enabled` |
| `chaos.gateway.jwt.revocation-fail-open` | `chaos.security.token.jwt.revocation-fail-open` |
| `chaos.web.reactive.security.jwt.revocation-check-enabled` | `chaos.security.token.jwt.revocation-check-enabled` |
| `chaos.web.reactive.security.jwt.revocation-fail-open` | `chaos.security.token.jwt.revocation-fail-open` |
| `chaos.gateway.jwt.clock-skew` | `chaos.security.token.jwt.clock-skew` |
| `chaos.web.reactive.security.jwt.clock-skew` | `chaos.security.token.jwt.clock-skew` |
| `chaos.gateway.jwt.issuer-uri` | `spring.security.oauth2.resourceserver.jwt.issuer-uri` |
| `chaos.gateway.jwt.jwk-set-uri` | `spring.security.oauth2.resourceserver.jwt.jwk-set-uri` |
| `chaos.gateway.jwt.jws-algorithms` | `spring.security.oauth2.resourceserver.jwt.jws-algorithms` |
| `chaos.gateway.jwt.audiences` | `spring.security.oauth2.resourceserver.jwt.audiences` |
| `chaos.web.reactive.security.jwt.issuer-uri` | `spring.security.oauth2.resourceserver.jwt.issuer-uri` |
| `chaos.web.reactive.security.jwt.jwk-set-uri` | `spring.security.oauth2.resourceserver.jwt.jwk-set-uri` |
| `chaos.web.reactive.security.jwt.jws-algorithms` | `spring.security.oauth2.resourceserver.jwt.jws-algorithms` |
| `chaos.web.reactive.security.jwt.audiences` | `spring.security.oauth2.resourceserver.jwt.audiences` |
| `chaos.gateway.jwt.validation-enabled` | 删除。网关不验签、由下游资源服务验签的部署改为在网关设置 chaos.security.enabled=false |
| `chaos.security.opaque-token.introspection-uri` | `spring.security.oauth2.resourceserver.opaquetoken.introspection-uri` |
| `chaos.security.opaque-token.client-id` | `spring.security.oauth2.resourceserver.opaquetoken.client-id` |
| `chaos.security.opaque-token.client-secret` | `spring.security.oauth2.resourceserver.opaquetoken.client-secret` |
| `chaos.security.opaque-token.cache-ttl` | `chaos.security.token.opaque.cache-ttl` |
| `chaos.security.opaque-token.cache-max-size` | `chaos.security.token.opaque.cache-max-size` |
| `chaos.security.opaque-token.connect-timeout` | `chaos.security.token.opaque.connect-timeout` |
| `chaos.security.opaque-token.read-timeout` | `chaos.security.token.opaque.read-timeout` |
| `chaos.gateway.opaque-token.introspection-uri` | `spring.security.oauth2.resourceserver.opaquetoken.introspection-uri` |
| `chaos.gateway.opaque-token.client-id` | `spring.security.oauth2.resourceserver.opaquetoken.client-id` |
| `chaos.gateway.opaque-token.client-secret` | `spring.security.oauth2.resourceserver.opaquetoken.client-secret` |
| `chaos.gateway.opaque-token.cache-ttl` | `chaos.security.token.opaque.cache-ttl` |
| `chaos.gateway.opaque-token.cache-max-size` | `chaos.security.token.opaque.cache-max-size` |
| `chaos.gateway.opaque-token.timeout` | `chaos.security.token.opaque.read-timeout` |
| `chaos.web.reactive.security.opaque-token.introspection-uri` | `spring.security.oauth2.resourceserver.opaquetoken.introspection-uri` |
| `chaos.web.reactive.security.opaque-token.client-id` | `spring.security.oauth2.resourceserver.opaquetoken.client-id` |
| `chaos.web.reactive.security.opaque-token.client-secret` | `spring.security.oauth2.resourceserver.opaquetoken.client-secret` |
| `chaos.web.reactive.security.opaque-token.cache-ttl` | `chaos.security.token.opaque.cache-ttl` |
| `chaos.web.reactive.security.opaque-token.cache-max-size` | `chaos.security.token.opaque.cache-max-size` |
| `chaos.web.reactive.security.opaque-token.timeout` | `chaos.security.token.opaque.read-timeout` |

#### 3. 熔断与超时：一套默认值 chaos.resilience.*

| 1.0.x 旧键 | 2.0.0 新键 / 处理方式 |
| --- | --- |
| `chaos.cloud.resilience.enabled` | `chaos.resilience.enabled` |
| `chaos.cloud.resilience.call-timeout` | `chaos.resilience.call-timeout` |
| `chaos.cloud.resilience.failure-rate-threshold-pct` | `chaos.resilience.failure-rate-threshold-pct` |
| `chaos.cloud.resilience.max-concurrent-calls` | `chaos.resilience.max-concurrent-calls` |
| `chaos.cloud.resilience.minimum-number-of-calls` | `chaos.resilience.minimum-number-of-calls` |
| `chaos.cloud.resilience.permitted-number-of-calls-in-half-open-state` | `chaos.resilience.permitted-number-of-calls-in-half-open-state` |
| `chaos.cloud.resilience.sliding-window-size` | `chaos.resilience.sliding-window-size` |
| `chaos.cloud.resilience.wait-duration-in-open-state` | `chaos.resilience.wait-duration-in-open-state` |
| `chaos.cloud.resilience.services` | `chaos.resilience.services` |
| `chaos.gateway.resilience.enabled` | `chaos.resilience.enabled` |
| `chaos.gateway.resilience.call-timeout` | `chaos.resilience.call-timeout` |
| `chaos.gateway.resilience.failure-rate-threshold-pct` | `chaos.resilience.failure-rate-threshold-pct` |
| `chaos.gateway.resilience.max-concurrent-calls` | `chaos.resilience.max-concurrent-calls` |
| `chaos.gateway.resilience.minimum-number-of-calls` | `chaos.resilience.minimum-number-of-calls` |
| `chaos.gateway.resilience.permitted-number-of-calls-in-half-open-state` | `chaos.resilience.permitted-number-of-calls-in-half-open-state` |
| `chaos.gateway.resilience.sliding-window-size` | `chaos.resilience.sliding-window-size` |
| `chaos.gateway.resilience.wait-duration-in-open-state` | `chaos.resilience.wait-duration-in-open-state` |
| `chaos.web.reactive.client.resilience.enabled` | `chaos.resilience.enabled` |
| `chaos.web.reactive.client.resilience.call-timeout` | `chaos.resilience.call-timeout` |
| `chaos.web.reactive.client.resilience.failure-rate-threshold-pct` | `chaos.resilience.failure-rate-threshold-pct` |
| `chaos.web.reactive.client.resilience.max-concurrent-calls` | `chaos.resilience.max-concurrent-calls` |
| `chaos.web.reactive.client.resilience.minimum-number-of-calls` | `chaos.resilience.minimum-number-of-calls` |
| `chaos.web.reactive.client.resilience.permitted-number-of-calls-in-half-open-state` | `chaos.resilience.permitted-number-of-calls-in-half-open-state` |
| `chaos.web.reactive.client.resilience.sliding-window-size` | `chaos.resilience.sliding-window-size` |
| `chaos.web.reactive.client.resilience.wait-duration-in-open-state` | `chaos.resilience.wait-duration-in-open-state` |

#### 4. 生产安全检查：统一 chaos.production-safety.*

| 1.0.x 旧键 | 2.0.0 新键 / 处理方式 |
| --- | --- |
| `chaos.authorization.production-safety.enabled` | `chaos.production-safety.enabled` |
| `chaos.authorization.production-safety.fail-fast` | `chaos.production-safety.fail-fast` |
| `chaos.authorization.production-safety.production-mode` | `chaos.production-safety.production-mode` |
| `chaos.authorization.production-safety.profiles` | `chaos.production-safety.profiles` |
| `chaos.authorization.production-safety.allow-generated-jwk` | 值为 `true` 时把 `generated-jwk` 加入 `chaos.production-safety.allowed-unsafe-defaults`；`false` 直接删除 |
| `chaos.authorization.production-safety.allow-localhost-issuer` | 值为 `true` 时把 `localhost-issuer` 加入 `chaos.production-safety.allowed-unsafe-defaults`；`false` 直接删除 |
| `chaos.authorization.production-safety.allow-memory-authorization-store` | 值为 `true` 时把 `memory-authorization-store` 加入 `chaos.production-safety.allowed-unsafe-defaults`；`false` 直接删除 |
| `chaos.authorization.production-safety.allow-memory-client-store` | 值为 `true` 时把 `memory-client-store` 加入 `chaos.production-safety.allowed-unsafe-defaults`；`false` 直接删除 |
| `chaos.authorization.production-safety.allow-memory-session-registry` | 值为 `true` 时把 `memory-session-registry` 加入 `chaos.production-safety.allowed-unsafe-defaults`；`false` 直接删除 |
| `chaos.authorization.production-safety.allow-noop-audit-publisher` | 值为 `true` 时把 `noop-audit-publisher` 加入 `chaos.production-safety.allowed-unsafe-defaults`；`false` 直接删除 |
| `chaos.authorization.production-safety.allow-noop-client-secret` | 值为 `true` 时把 `noop-client-secret` 加入 `chaos.production-safety.allowed-unsafe-defaults`；`false` 直接删除 |
| `chaos.authorization.production-safety.allow-noop-jwt-revocation-service` | 值为 `true` 时把 `noop-jwt-revocation-service` 加入 `chaos.production-safety.allowed-unsafe-defaults`；`false` 直接删除 |
| `chaos.authorization.production-safety.allow-noop-kickout-service` | 值为 `true` 时把 `noop-kickout-service` 加入 `chaos.production-safety.allowed-unsafe-defaults`；`false` 直接删除 |

#### 5. 授权服务器认证端点配额写成一行 "<limit>/<window>"

| 1.0.x 旧键 | 2.0.0 新键 / 处理方式 |
| --- | --- |
| `chaos.authorization.rate-limit.login.per-ip.limit` | `chaos.authorization.rate-limit.login.per-ip` 的 `<limit>` 部分（与 `.window` 合并为 `<limit>/<window>`，如 `60/1m`） |
| `chaos.authorization.rate-limit.login.per-ip.window` | `chaos.authorization.rate-limit.login.per-ip` 的 `<window>` 部分 |
| `chaos.authorization.rate-limit.login.global.limit` | `chaos.authorization.rate-limit.login.global` 的 `<limit>` 部分（与 `.window` 合并为 `<limit>/<window>`，如 `60/1m`） |
| `chaos.authorization.rate-limit.login.global.window` | `chaos.authorization.rate-limit.login.global` 的 `<window>` 部分 |
| `chaos.authorization.rate-limit.sms-send.per-ip.limit` | `chaos.authorization.rate-limit.sms-send.per-ip` 的 `<limit>` 部分（与 `.window` 合并为 `<limit>/<window>`，如 `60/1m`） |
| `chaos.authorization.rate-limit.sms-send.per-ip.window` | `chaos.authorization.rate-limit.sms-send.per-ip` 的 `<window>` 部分 |
| `chaos.authorization.rate-limit.sms-send.per-mobile.limit` | `chaos.authorization.rate-limit.sms-send.per-mobile` 的 `<limit>` 部分（与 `.window` 合并为 `<limit>/<window>`，如 `60/1m`） |
| `chaos.authorization.rate-limit.sms-send.per-mobile.window` | `chaos.authorization.rate-limit.sms-send.per-mobile` 的 `<window>` 部分 |
| `chaos.authorization.rate-limit.sms-send.global.limit` | `chaos.authorization.rate-limit.sms-send.global` 的 `<limit>` 部分（与 `.window` 合并为 `<limit>/<window>`，如 `60/1m`） |
| `chaos.authorization.rate-limit.sms-send.global.window` | `chaos.authorization.rate-limit.sms-send.global` 的 `<window>` 部分 |
| `chaos.authorization.rate-limit.captcha.per-ip.limit` | `chaos.authorization.rate-limit.captcha.per-ip` 的 `<limit>` 部分（与 `.window` 合并为 `<limit>/<window>`，如 `60/1m`） |
| `chaos.authorization.rate-limit.captcha.per-ip.window` | `chaos.authorization.rate-limit.captcha.per-ip` 的 `<window>` 部分 |
| `chaos.authorization.rate-limit.captcha.global.limit` | `chaos.authorization.rate-limit.captcha.global` 的 `<limit>` 部分（与 `.window` 合并为 `<limit>/<window>`，如 `60/1m`） |
| `chaos.authorization.rate-limit.captcha.global.window` | `chaos.authorization.rate-limit.captcha.global` 的 `<window>` 部分 |

#### 6. 开关精简

| 1.0.x 旧键 | 2.0.0 新键 / 处理方式 |
| --- | --- |
| `chaos.authorization.enabled` | 删除。引入 chaos-authorization-starter 即启用授权服务器 |
| `chaos.process.enabled` | 删除。引入 chaos-process-starter 即启用流程引擎 |
| `chaos.nacos.enabled` | 删除。引入 chaos-cloud-nacos-starter 即启用 Nacos 约定；整体关闭 Nacos 用 spring.cloud.nacos.discovery.enabled / spring.cloud.nacos.config.enabled |
| `chaos.audit.operation-log-enabled` | 删除。@OperationLog 注解驱动，不标注即不记录；整体关闭审计用 chaos.audit.enabled=false |
| `chaos.mybatis.optimistic-lock.enabled` | 删除。乐观锁拦截器只作用于标注 @Version 的实体字段，不标注即不生效 |
| `chaos.diagnostics.startup-report.enabled` | `chaos.diagnostics.enabled` |
| `chaos.diagnostics.web-stack-check.enabled` | 删除。并入整体开关 chaos.diagnostics.enabled |
| `chaos.diagnostics.outbox-schema-check.enabled` | 删除。并入整体开关 chaos.diagnostics.enabled |

#### 兜底：整组已移除的前缀

| 1.0.x 旧键 | 2.0.0 新键 / 处理方式 |
| --- | --- |
| `chaos.web.reactive` | 删除。chaos.web.reactive.* 已全部并入 chaos.web.* / chaos.security.* / chaos.cloud.* / chaos.resilience.* |
| `chaos.gateway.jwt` | 删除。网关 JWT 配置改用 spring.security.oauth2.resourceserver.jwt.* 与 chaos.security.token.jwt.* |
| `chaos.gateway.opaque-token` | 删除。网关 opaque token 配置改用 spring.security.oauth2.resourceserver.opaquetoken.* 与 chaos.security.token.opaque.* |
| `chaos.gateway.token` | 删除。网关令牌模式改用 chaos.security.token.type |
| `chaos.security.opaque-token` | 删除。opaque token 配置改用 spring.security.oauth2.resourceserver.opaquetoken.* 与 chaos.security.token.opaque.* |
| `chaos.security.jwt` | 删除。JWT 撤销检查改用 chaos.security.token.jwt.* |
| `chaos.cloud.resilience` | 删除。熔断与超时改用 chaos.resilience.* |
| `chaos.authorization.production-safety` | 删除。授权服务器生产安全检查改用 chaos.production-safety.* |
| `chaos.tenant.servlet-filter` | 删除。改用 chaos.tenant.filter.* |
| `chaos.tenant.reactive-filter` | 删除。改用 chaos.tenant.filter.* |
| `chaos.mybatis.optimistic-lock` | 删除。乐观锁拦截器只作用于标注 @Version 的实体字段 |

## 1.0.0 → 1.0.1

需要动手的地方：表结构、自定义 SPI 实现和需要确认的配置。

### 1. 表结构

#### 1.1 Outbox 表增加 `ordering_key`（可选）

新版建表脚本给 `chaos_mq_outbox` 增加了 `ordering_key` 列和索引。**不加这一列时行为与 1.0.0 相同**，只是不支持同键严格顺序。
需要按顺序键严格有序派发时，在已有表上执行：

MySQL 8 / MariaDB 10.6+：

```sql
alter table chaos_mq_outbox
    add column ordering_key varchar(255) null,
    add key idx_chaos_mq_outbox_ordering (ordering_key, status, id);
```

PostgreSQL：

```sql
alter table chaos_mq_outbox add column if not exists ordering_key varchar(255);
create index if not exists idx_chaos_mq_outbox_ordering on chaos_mq_outbox (ordering_key, status, id);
```

H2 / 其他数据库：

```sql
alter table chaos_mq_outbox add column if not exists ordering_key varchar(255);
create index if not exists idx_chaos_mq_outbox_ordering on chaos_mq_outbox (ordering_key, status, id);
```

注意：

- 加列后，只要消息带了顺序键（`MessageEnvelope#withOrderingKey`），同一键下更早的消息没发完，后面的消息就不会派发。
  不需要严格顺序时配置 `chaos.mq.outbox.strict-ordering=false`。
- 加列之前已经入库的消息 `ordering_key` 为空，不受影响。

#### 1.2 Redis 延迟队列

`DelayQueueTemplate` 改用 ZSET + Lua 实现，启动时会自动把旧 `RDelayedQueue` 中的数据转移过来，不需要手工迁移。
滚动升级期间，旧版本实例无法消费新格式的消息，建议先停掉旧实例的消费，或一次性完成发布。

### 2. 自定义 SPI 实现

下列接口新增了默认方法，不覆盖也能编译运行，但会退回到较弱的语义：

| 接口 | 新方法 | 不覆盖时的后果 |
|---|---|---|
| `AuthorizationKickoutService` | `kickout(user, client, loginContext, retainedAuthorizationId)` | 互踢时可能把刚签发的新会话一起踢掉 |
| `LoginFailureLimiter` | `tryAcquireAttempt` / `releaseAttempt` | 并发登录可以绕过失败次数上限 |
| `IdempotentRepository` | `acquire(key, ttl, fingerprint)` | 开启载荷指纹时，加锁和指纹比较不是原子的，并发请求可能被误判为 422 |
| `FileTaskRepository` | `saveIfStatus(task, expected)` | 状态转换先读后写，不是原子的 |
| `ServiceTokenProvider` | `invalidate(String staleToken)` | 退回无参 `invalidate()`，并发 401 时可能连续清掉刚刷新的令牌 |

其他需要注意的 SPI 变化：

- 自定义 `RateLimiter` 需要读取新增的 `RateLimitContext#window()`。忽略它的实现会把"每小时 10 次"当成"每秒 10 次"，
  认证端点的短信、登录配额就形同虚设。
- 自定义 `MessagePublisher` 可能收到 `RawJsonPayload` 类型的载荷（派发实例加载不到载荷类时原样透传原始 JSON）。
- `RedisApiCredentialProvider.delete` 改为写墓碑，删除后不会被静态配置"复活"；要恢复静态兜底，请改用 `purge`。
- Saga 步骤失败时会补偿失败步骤本身，补偿实现必须能处理"正向操作没有发生"的情况；不需要时让
  `SagaStep#compensateOnFailure()` 返回 `false`。
- 自定义代码生成模板：`tableComment` 现在是 Javadoc 转义后的值，要放进字符串字面量请改用 `tableCommentLiteral`。

### 3. 需要确认的配置

- **业务单号 `date-pattern`**：粒度必须不粗于 `reset`、数字字段必须定宽，否则启动失败，见
  [业务单号](capabilities/business-number.md)。
- **授权服务器部署在代理后面**：必须配置 `chaos.authorization.trusted-proxies`（未配置时沿用
  `chaos.web.forwarding.trusted-proxies`）。认证端点配额默认启用并按客户端 IP 计数，不配置时所有用户共用代理 IP 的配额。
- **Outbox 抢占策略**：`auto` 只在 PostgreSQL 上、并且有管理同一 DataSource 的事务管理器时使用 `FOR UPDATE SKIP LOCKED`；MySQL / MariaDB 需显式配置 `claim-strategy=skip-locked`。
  想保持原来的行为，配置 `chaos.mq.outbox.claim-strategy=conditional-update`。
- **服务委托**：启用服务委托时，任一调用方的 `path-prefixes` 为空会导致启动失败；要放行全部路径，显式配置 `["/"]`。
- **ABAC `BETWEEN`**：原先写成 `["18:00","09:00"]` 这类下界大于上界的时间区间，现在表示跨午夜区间。
  其他类型（数字、日期）下界大于上界的策略现在会被拒绝。Redis 策略解析失败时回退到上一次成功加载的策略或本地快照，
  但两者都没有（例如新实例首次启动）时会拒绝所有受保护请求。升级前先用下面的命令找出这类策略并修正（key 按实际配置替换）：

  ```bash
  redis-cli --raw GET chaos:security:access:policies | jq -r '
    .[] | . as $p | (.conditions // [])[]
    | select(.operator == "BETWEEN" and (.values | length) == 2)
    | select((.values[0] | test("^[0-9]{2}:[0-9]{2}")) | not)
    | select(((.values[0] | tonumber? ) // .values[0]) > ((.values[1] | tonumber?) // .values[1]))
    | "\($p.id): \(.left) BETWEEN \(.values)"'
  ```

  有输出就说明对应策略需要把上下界对调（或改写成两条策略）后再升级。
- **定时任务最短持锁**：`chaos.job.lock.min-hold-time` 默认 `1s`，多实例下秒级或更密的任务可能跳过调度点，需要时调小或设为 `0`。
- **MQ 消费端租户信任**：外部可投递的 topic 应通过 `chaos.mq.consumer.trusted-topics` 排除在外，否则会从消息头还原租户和用户。

### 4. 数据与审计

- **审计字段**：能取到当前操作人时，插入会用当前操作人覆盖实体上已有的 `createdBy` / `updatedBy`。需要保留原值的数据迁移，
  请在没有登录上下文的线程里执行。
- **审计查询**：`JdbcAuditEventRepository.find()` 指定的租户与当前租户不一致时返回 `COMMON_FORBIDDEN`，跨租户查询改用
  `findAcrossTenants`。
- **Excel 导出**：不再在单元格内容前加 `'`，改用"引号前缀"单元格样式防公式注入。依赖导出内容带 `'` 的下游解析需要调整。

### 5. Kubernetes 参考清单

`deploy/k8s` 中的 Deployment 去掉了 `replicas`，副本数交给 HPA（`minReplicas: 2`）管理；HPA 只按 CPU 扩缩。
首次用新清单执行 `kubectl apply` 时，Kubernetes 会因为字段被移除把副本数短暂重置为 1，随后由 HPA 恢复到 2。
对线上影响敏感的话，先执行一次：

```bash
kubectl -n chaos-system apply view-last-applied deployment/<name> -o yaml \
  | sed '/^  replicas:/d' \
  | kubectl -n chaos-system apply set-last-applied -f -
```
