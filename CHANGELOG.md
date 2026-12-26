# Changelog

所有重要变更都记录在这里。版本格式遵循语义化版本：`MAJOR.MINOR.PATCH`。

## 4.4.0 — 2026-12-19

### 新增

- `chaos-ai` 多模态 `ChatMessage`（文本 + 图片）：
  - 新增 `ContentPart` 密封接口，包含 `TextPart`、`ImageDataPart`（允许 `image/png`、`image/jpeg`、`image/webp`、`image/gif`，拒绝 `data:` URI 前缀，零分配校验标准 Base64 与 10 MiB 上限，`toString()` 不输出原始 Base64）与 `ImageUrlPart`（仅允许带主机的 `https://` 地址，支持可选 `detail`：`auto` / `low` / `high`）。
  - `ChatMessage` 新增 `List<ContentPart> parts` 字段（仅 `USER` 角色允许携带，保留原有 4 参与 5 参构造器完全兼容）、`user(List<ContentPart>)` / `user(String, List<ContentPart>)` 工厂、`hasMedia()` 与 `withoutMedia()`（剥离图片并替换为 `[图片]` 占位文本）。
  - `ChatRequest` 新增 `hasMedia()` 与多模态 `Builder.user(...)` 重载；`ModelInfo.requireSupports` 发送前按 `ModelCapabilities.vision()` 校验，未开启时抛出 `AI_CAPABILITY_UNSUPPORTED`，`FallbackChatModel` 自动跳过不支持视觉的候选模型。
  - `OpenAiCompatibleCodec` 保持纯文本消息为字符串 `content`，含媒体时编码为 `content` 数组（`text` + `image_url`）；`AnthropicCodec` 编码为 `image` 内容块（`Base64ImageSource` / `UrlImageSource`，忽略 `detail`）。
  - `MaskingChatModel` 仅脱敏多模态消息中的 `TextPart`，不改动图片 Base64 数据与图片地址。
  - `ChatMessageJson` 支持 `parts` 编解码，纯文本消息不输出 `parts`，向下兼容不含 `parts` 的历史 JSON。
  - `ChatAssistant` 新增接收 `List<ContentPart>` 与 `(String, List<ContentPart>)` 的 `chat` / `stream` 重载；本轮工具调用循环内保留图片，写入 `ChatMemory` 时通过 `withoutMedia()` 替换为 `[图片]` 占位文本，避免存储膨胀或复用过期签名链接。
- `chaos-ai` / `chaos-web` / `chaos-web-reactive` 流式推理与多模态 SSE 支持：
  - `AssistantListener` 新增默认空实现 `onReasoning(String delta)`，`ChatAssistant` 流式转发模型思考过程增量（取消后停止转发）。
  - `AssistantSse` 与 `AssistantFlux` 新增 `stream(ChatAssistant, String, List<ContentPart>)` 及带前缀文本的重载，并将 `onReasoning` 输出为 `reasoning` SSE 事件。
- `chaos-test-support` / `chaos-web` / `chaos-http-client` / `chaos-gateway` / `chaos-core` 增强：
  - `DddArchitectureAssertions` 新增应用层端口/写端口（`*Store`）/契约/辅助类/`Result` 泄漏及自有门面等架构守卫，并允许应用服务内定义私有嵌套 record。
  - 新增 `@ChaosWebMvcTest` 元注解以简化 Spring Boot 4 WebMvc 切片测试；`chaos-web` 与 `chaos-web-reactive` 新增 `fail-on-null-for-primitives`（默认 `false`）以兼容 Jackson 3 与旧契约。
  - 新增 `CodeAllocator`、`ServiceExchangeClientFactory`、`BoundedClientHttpResponseInterceptor`，以及网关 `OAuth2GrantTypeRestriction` / `AuthResponseEnvelope` 过滤器。

- `chaos-mq` 消费端 Inbox：`chaos.mq.consumer.inbox.enabled=true` 时去重记录与业务数据在同一事务提交，需要执行 `db/chaos-mq-inbox-schema-*.sql`；直接写在监听方法里的逻辑使用 `InboxTemplate.executeOnce`。
- `chaos-mq` Outbox 并行派发：`chaos.mq.outbox.dispatcher.concurrency`（默认 1，行为不变），相同顺序键的消息仍依次发送。
- `chaos-redis` 延迟队列死信：无法解码的消息移入死信，不再无限重投或丢失；新增 `deadLetter`、`deadLetters`、`replayDeadLetter`、`deleteDeadLetter`。
- 单号序列表定期清理：设置 `chaos.number.jdbc.retention` 后自动删除过期周期，默认不清理。
- `chaos-ai`：新增 `ChatModelsFactory`，可以在运行期按页面维护的配置创建模型，观测、审计、价格与每日配额与配置文件里的模型一致。
- `chaos-ai`：每日配额的上限可以按租户给出并随时变化，注册 `TokenQuotaLimits` 即可；`TokenQuota.usage` 返回当天的用量与上限。
- `chaos-ai`：新增 `TokenEstimator`。厂商没有返回用量，或同步调用等待时被中断，每日配额按估算计入，不再记为 0。
- `chaos-ai`：
  - 结构化输出 `StructuredChat`：按 Java 类型返回并校验，不合格自动重试；新增错误码 `AI_OUTPUT_INVALID`。
  - 提示词版本与灰度发布 `chaos.ai.prompts`，支持配置文件与数据库存储，助手通过 `prompt` 引用。
  - 模型单价 `chaos.ai.models.*.price`，费用写入指标 `chaos.ai.cost` 与审计；离线评测 `Evaluation`。
  - 向量模型 `chaos.ai.embeddings` 与知识库 `chaos.ai.rag`：pgvector 存储，按租户与用户、部门、角色过滤，可作为助手工具。
  - MCP：`chaos.ai.mcp.server` 以登录用户身份向外部 AI 客户端开放工具，需要确认的工具由本人在业务系统内批准；`chaos.ai.mcp.clients` 引入外部 MCP 服务的工具。需要引入 `io.modelcontextprotocol.sdk:mcp`。
  - MCP 供内部智能体平台使用：`allowed-clients` 限制可以连接的客户端；`confirmation-path` 提供用户确认接口，`delegated-clients` 里的客户端不能调用它；
    工具 `chaos_confirmation_status` 与 `ToolConfirmations.outcome` 查询确认后的结果；`McpRemoteTools` 新增 `availableSpecs`、`invoke`。
    自行实现 `ToolConfirmationStore` 时重写 `saveOutcome`、`findOutcome` 才能查到结果。
  - `@AiTool` 新增 `check`、`ToolCallback` 新增 `check(String)`：需要确认的工具先检查参数再登记确认，不合格时直接返回给模型。
  - 生产环境开启 MCP 服务端时必须填写 `allowed-clients`，否则拒绝启动；放行名称 `ai-mcp-any-client`。
- `chaos-authorization` 支持派生授权：`ChaosGrantAuthenticationHandler.parentAuthorizationId` 返回来源授权后，来源会话退出、被强制下线
  或被互踢时，派生的授权一并撤销。
- `chaos-core` 新增 `SqlIdentifiers` 与 `DatabaseType`，统一框架自有表的表名校验与数据库识别；架构测试固定“框架自有表用 JDBC、业务表用 MyBatis”。
- `chaos-authorization`：
  - 两步验证 `chaos.authorization.mfa`：第一步返回 `mfa_required` 与 `mfa_token`，第二步使用 `grant_type=mfa`；内置动态口令，业务实现 `TotpSecretSource`。
  - 外部身份登录 `grant_type=external`：LDAP / AD、企业微信、钉钉，业务实现 `loadByExternalIdentity`。
  - 登录配额 `chaos.authorization.rate-limit.login.grant-types` 的默认值加入 `external` 与 `mfa`；自行配置过该项的应用需要手工加入。
  - `PasswordGrantAuthenticationHandler.lockKey` / `accountLockKey` 公开，管理员解锁账号时用它们定位登录失败计数，不再自行拼接 key。
- `chaos-security-api` 新增 `com.chaos.security.api.mfa.Totp`（动态口令的生成与校验），资源服务器无需引入 `chaos-authorization` 即可使用。
- `chaos-security-api` 新增 `com.chaos.security.api.mfa.MfaSecretCipher`：动态口令密钥的 AES-256-GCM 加解密，供多个服务共用同一密文格式。
- `chaos-tenant` 新增 `RedisTenantStatusProvider`：`chaos.tenant.redis-status.enabled=true` 并设置 `key-prefix` 后，从 Redis 读取租户中心写入的状态。
- `DistributedJobRunner` 新增 `runQuietly`：失败只记录日志，供定时任务与启动校准使用。
- `chaos-tenant` 新增 `TenantContext.callAs` / `runAs`：在指定租户上下文中执行，结束后恢复。
- `chaos-audit` 的 `@OperationLog` 新增 `targetType`、`targetId`，写入同名审计属性，用于按操作对象查询。
- `chaos-test-support` 新增三个按需断言：`DddArchitectureAssertions.assertRootPackagesDoNotCoupleModules`（根包 `shared` 不依赖业务包、
  业务包不依赖根 `config`）、`assertModulesHaveFourLayers`（业务包四层完整）与 `MapperSqlConventions.assertNoJdbcAccess`。
  `assertApplicationPortsImplementedOnlyInInfrastructure` 允许多业务包服务的根 `config` 桥接实现端口。
- `chaos doctor` 检查 Spring JDBC 的使用（开发规范 16.1），确需使用的类标注 `@SuppressWarnings("chaos-jdbc")`。

- 可靠通知：`NotificationService.sendReliably` 随业务事务写入 outbox，提交后发送并重试，每个接收方互不影响；通过
  `chaos.service.notify.outbox-enabled=true` 开启，不需要 Kafka / RocketMQ。
- `chaos-mq` 新增 `OutboxMessageRoute`，让指定主题的 outbox 消息在本进程内处理。
- `chaos-service` 新增 `SignedWebhookClient` 与 `WebhookSignature`，统一签名 Webhook 的发送与校验。
- `chaos-mq` 上下文头签名：配置 `chaos.mq.context-signature.secret`（至少 32 字节，`previous-secrets` 用于轮换）后，`OutboxPublisher` 与 Kafka / RocketMQ
  发布器对消息 ID、topic、租户、用户做 HMAC-SHA256 签名（消息头 `chaos-context-signature`），消费端验签通过才还原租户与用户；新增 `ContextHeaderSigner`。
- `chaos-mq` RocketMQ 死信查看与重放：`chaos.mq.consumer.rocketmq-dead-letter.replay-endpoint-enabled=true` 后提供 `/actuator/chaosMqRocketDlq/{消费组}`，
  与 Kafka 的 `chaosMqKafkaDlt` 对齐；新增 `RocketMqDeadLetterReplayer`、`RocketMqDeadLetterQueue`。
- `chaos-mq` 新增 `chaos.mq.outbox.trusted-payload-packages`：限制 outbox 载荷按消息头类名还原的包范围，其余类型原样透传 JSON；默认不限制。
- 运维端点清理保留期下限：`chaos.mq.outbox.ops-endpoint.min-retention`（默认 `PT1H`）、`chaos.process.ops-endpoint.min-retention`（默认 `P1D`）；
  `chaosMqOutboxOps`、`chaosProcessOps`、`chaosFileTasks` 的重放、清理、维护操作记录 WARN 日志（操作、参数、结果、操作人）。
- `FileTaskService` 新增 `findInternal` / `openResultInternal`，供服务端读取没有提交人的任务；`DistributedJobRunner` 新增 `hasDistributedLock`。
- 代码生成器自定义模板支持列循环与条件区块（`{{#columns}}`、`{{#editableColumns}}`、`{{^last}}` 等）；模板只解析一次，变量值不会被二次解析，
  区块写错或 `javaType` 非法时报错。
- `chaos-cli` 新增可独立分发的可执行 jar（`chaos-cli-<version>-exec.jar`），`scripts/chaos` 支持 `CHAOS_CLI_JAR` 和同目录 jar；
  生成的生产配置默认关闭 springdoc，`mq-consumer` 模板带 `trusted-topics`。
- `NotificationService.sendAsync` 增加并发上限与有界排队（`chaos.service.notify.async-max-concurrency` 默认 64，`async-queue-capacity` 默认 1024），
  超限时 future 以新增的 `NotificationRejectedException` 失败并计指标 `outcome=rejected`。
- `Notification`、`NotificationService`、`NotificationChannel` 去掉 `@Beta`，纳入 API 兼容检查。
- 工程：`.github/workflows/publish.yml`（`v*` 标签触发：verify、API 兼容检查、发布 Maven 仓库与 PyPI）、`dependency-scan.yml`（每日 OSV-Scanner 扫描聚合 SBOM）、
  `renovate.json`（只开安全更新）、`scripts/check-release-versions.py`、`scripts/install-api-baseline.sh`；PR 流水线新增 `api-compatibility` 作业。
- 运维操作审计：`chaos-core` 新增 `OpsAuditRecorder` / `OpsAuditEvent`；`chaosMqOutboxOps`、`chaosProcessOps`、`chaosFileTasks`、
  `chaosMqKafkaDlt`、`chaosMqRocketDlq` 的写操作在引入 chaos-audit 后发布为审计事件（动作 `ops.<端点 ID>.<操作>`），否则只记日志。
- `chaos-mybatis`：`chaos.mybatis.data-scope.required-tables` 登记必须带数据权限的表，访问它们而没有生效的 `@DataScope` 时按
  `missing-scope-behavior` 告警（默认）或拒绝；`chaos.mybatis.tenant.datasource-idle-timeout` 淘汰空闲的动态租户数据源（默认不淘汰），
  `ChaosDynamicRoutingDataSource.evictIdleTenantDataSources`。
- `chaos-redis`：`chaos.redis.json.key-prefix-enabled` / `tenant-scoped` 让 `RedisJsonOperations` 默认 Bean 带应用前缀与租户段
  （默认关闭，已有 key 不受影响）；新增 `RedisJsonOperations.withTenantScope()`。
- `chaos-core` 新增 `TextValues.firstNonBlank` / `firstNonBlankTrimmed`，替换各模块的私有拷贝。
- `PushService`、`@OperationLog` 去掉 `@Beta`，纳入 API 兼容检查。
- 启动报告的 `mq`、`storage` 条目增加上下文签名、受信 topic、内容嗅探与预签名 PUT 的状态；
  `chaos.production-safety.allowed-unsafe-defaults` 的值提示加入 `local-job-runner`。
- 架构测试：`chaos-excel`、`chaos-codegen`、`chaos-cli`、`chaos-process` 纳入契约根；禁用包检查覆盖 `import static` 与全限定名引用。
- `chaos-storage`：`ObjectStorageClient` 补齐 stat / exists / list（前缀 + 游标分页）/ copy / presignedPutUrl / 分片上传（initiate / uploadPart / complete / abort）
  和带用户元数据的 put，Local / MinIO / OSS 三个后端均实现，`PolicyEnforcingObjectStorageClient` 对新写入口施加同样的策略。
  - 统一运行期异常 `ObjectStorageException`，按 NOT_FOUND / ACCESS_DENIED / INVALID_ARGUMENT / UNAVAILABLE / UNKNOWN 分类。
  - 上传内容魔数嗅探（`chaos.storage.sniff-content-type`，默认开启）：声明类型与文件头不符，或内容为 HTML / SVG / XML / 可执行文件而白名单未显式列出时拒绝。
  - 本地卷保存内容类型、SHA-256 与用户元数据；新增 `chaos.storage.local-cleanup.*` 周期清理暂存文件和未完成的分片上传。

### 修复

- `chaos-ai`：引入 `chaos-redis-starter` 后，MCP 待确认调用、token 配额与会话历史仍可能使用进程内存储，生产环境会因此拒绝启动；现在固定优先使用 Redis。
- `chaos-redis`：使用 Redisson 时，SSE 推送与两级缓存的失效广播不再停在队列中。`OrderedRedisMessageListenerContainer` 的订阅调用此前占用了唯一的投递线程。
- `chaos-web`：SSE 建立连接后立即返回响应头，此前要等到第一条消息或心跳（默认 25 秒），与 `chaos-web-reactive` 一致。
- `chaos-gateway`：`AuthResponseEnvelope` 不再丢失上游响应头（`Set-Cookie`、`Cache-Control`、`Content-Type` 等），非 2xx 响应真正原样透传。
- `chaos-ai`：并发确认同一个 `@AiTool(confirm = true)` 调用时只执行一次；`ChatMemory` 新增默认方法 `claimToolCall` / `releaseToolCall`，
  自定义实现需要覆盖才有并发保护。
- `chaos-ai`：流式调用被取消，或输出一部分后失败时，按估算用量计入 token 配额，此前完全不计。
- `chaos-redis`：`RedissonDistributedLock` 查询持有状态失败时仍会释放锁；`execute` 的释放失败只记录日志，不再掩盖业务结果。
- `chaos-redis`：在 `@TransactionalEventListener(AFTER_COMMIT)`、`TransactionalSideEffects` 等提交后回调中写入或淘汰两级缓存时，
  L2 操作与失效广播不再丢失。
- `chaos-autoconfigure`：outbox 消息、JDBC 流程变量与 `RedisJsonOperations` 保存原值，不再写入 `@Sensitive` 掩码、大 `Long` 字符串
  和 `@Dict` Label；HTTP 响应不变。此前已写入的掩码值无法恢复；带 `@Sensitive` 的字段今后会以明文落库。
- `chaos-excel`：超过 15 位有效数字的 `Long`、`BigInteger`、`BigDecimal` 导出为文本单元格，不再丢失末尾几位。
- `chaos-authorization`：`loadByUserId` 拒绝刷新（用户停用、租户到期等）后不再由 Spring 默认实现继续处理并签发令牌；
  refresh token 的并发占用检查同样不再被绕过。
- `chaos-authorization`：客户端只撤销 access token 时，仍可刷新的会话保留在会话注册表中，按用户或租户强制下线不再漏掉它。
- `chaos-security-redis`：Redis 互踢同步移除会话注册表中的会话，在线列表不再显示已被踢的会话。
- `chaos-security-redis`：会话注册表索引改用带过期时间的 ZSET，活跃租户的索引不再只增不减，带 `limit` 的查询不再读取全部成员。
  升级前的 SET 索引读取时自动合并并随原 TTL 过期，无需迁移；滚动升级期间，旧版本实例查不到新实例登记的会话，
  按用户或租户强制下线请在全部实例升级后执行。
- `chaos-authorization`：退出登录端点支持表单参数 `refresh_token`，access token 过期后退出也能真正结束会话。前端需要同时提交两个 token。
- `chaos-http-client` / `chaos-web-reactive` / `chaos-autoconfigure`：获取服务令牌与 introspection 时按 RFC 6749 编码 Basic 凭据，
  含 `+`、`%` 的客户端密钥不再报 `invalid_client`。
- `mail` 通知渠道多个接收方共用一封邮件，彼此能看到地址；现在每人单独一封。异常消息不再包含可能带有收件地址的 SMTP 原文。
- `NotificationService.sendAsync` 在存在多个执行器时占用 JVM 公共线程池。
- `push` 通知渠道在没有事件 ID 时，客户端断线重连无法携带 `Last-Event-ID`。
- 代码生成器自定义模板：表注释、作者等变量值中的 `{{…}}` 不再被当作模板变量再次展开。
- `chaos-storage`：本地卷崩溃残留的 `.upload-*.tmp` 不再能被当作对象读取和列出，暂存文件改放到 `.chaos-tmp`，写完后原子移动。
- `OutboxDispatchScheduler`：派发中出现 `LinkageError` 等非致命 `Error` 后调度不再静默停止；`VirtualMachineError` 记录后继续上抛。
- `IdempotentMessageConsumer`：处理耗时超过 `processing-ttl`、完成标记保存失败时分别记录 WARN / ERROR，不再无日志地重复消费。
- `scripts/verify-api-compatibility.sh` 不再放过“基线里有该模块却没有对比报告”的静默跳过；`dependency-review` 作业权限改为 `pull-requests: write`；
  全部 GitHub Actions 钉到提交哈希。
- 版本号同步为 4.4.0（`pyproject.toml`、部署清单镜像 tag、文档）；文档订正（codegen `--author` 默认值、AGENTS.md 规则数、Spring Boot 版本表述、
  `MailNotificationChannel` Javadoc）。

### 安全加固与默认值变更（升级前必读）

以下各项改变了默认值或既有行为，每一项后面是恢复旧行为或适配的办法。

- **Redis 反序列化白名单**：`SafeJacksonRedisSerializer` 不再因为字段声明类型在白名单内就放过 `@class`，白名单外的类
  （包括嵌套在集合、白名单对象字段里的）一律拒绝。经 `RedisTemplate<String, Object>`、`@Cacheable` 存取业务对象的应用，
  升级前把业务包登记到 `chaos.redis.serializer.allowed-packages`，否则读取旧缓存会报反序列化失败。
- **多租户默认不再忽略 `sys_` 前缀表**：`chaos.mybatis.tenant.ignore-table-prefixes` 与
  `chaos.mybatis.data-scope.ignore-table-prefixes` 默认改为空。依赖旧默认值的应用显式配置 `[sys_]`，或把确实全局的表逐个写进
  `ignore-tables`。带租户列却命中忽略配置的表启动时告警。
- **生产环境识别**：激活的 profile 不在生产列表、也不在非生产列表（`dev`、`local`、`test`、`ci` 等，可用
  `chaos.production-safety.non-production-profiles` 追加）时按生产对待，`online`、`release` 这类名字不再绕过生产安全检查。
  完全没有激活 profile 时仍按非生产处理并在启动时告警；设置 `chaos.production-safety.require-explicit-environment=true`
  后按生产对待。
- **生产模式下危险开关直接阻止启动**（原先放任）：`chaos.mybatis.tenant.missing-tenant-behavior=IGNORE`、
  `chaos.mybatis.data-scope.empty-condition-behavior=IGNORE`、`chaos.mybatis.tenant.enabled=false`、
  `chaos.tenant.fail-closed=false`、`chaos.security.token.jwt.revocation-fail-open=true`、
  `chaos.redis.tenant-isolation-enabled=false`。确有需要时在 `chaos.production-safety.allowed-unsafe-defaults` 中具名放行：
  `mybatis-missing-tenant-ignore`、`mybatis-empty-data-scope-ignore`、`mybatis-tenant-disabled`、`tenant-fail-open`、
  `jwt-revocation-fail-open`、`redis-tenant-isolation-disabled`。
- **Servlet 资源服务器生产环境必须限定 JWT 签发方与受众**：使用 `spring.security.oauth2.resourceserver.jwt.*` 验签时，
  缺少 `issuer-uri` 或 `audiences` 阻止启动（放行名称 `jwt-issuer-audience-unrestricted`）。
- **授权服务器 Redis JWK 必须加密**：生产环境 `chaos.authorization.jwk.store-type=redis` 而没有配置
  `chaos.authorization.jwk.redis-encryption-key` 时阻止启动（放行名称 `plaintext-redis-jwk`）。
- **超级管理员角色**：`chaos.security.access.admin-roles` 与 `chaos.gateway.access.admin-roles` 的默认值由 `admin` 改为
  `platform:super-admin`，业务里自建的 `admin` 角色不再跳过权限判断；`LoginUser.hasPermission` 同步调整。仍要使用 `admin`
  时显式配置 `admin-roles: [admin]`。新增 `admin-tenant-ids`（为空时取 `chaos.tenant.platform-tenant-id`）：
  配置后超级管理员角色只对这些租户的用户生效。
- **权限编码不能冒充角色或作用域**：以 `ROLE_`、`SCOPE_` 开头的权限编码不再转换成 Spring Security authority
  （`LoginUser.permissions()` 中保留，`@Permission` 不受影响），并告警一次。
- **限流存储故障默认拒绝**：`chaos.web.rate-limit.fail-open` 与 `chaos.gateway.rate-limit.fail-open` 默认改为 `false`，
  Redis 不可用时被限流的接口返回 429。更看重可用性时设回 `true`，或按接口用 `@RateLimit(onError = ALLOW)` 放行。
- **租户状态服务不可用返回 503**：Redis 读取失败时先沿用最近一次成功读到的状态（`chaos.tenant.redis-status.stale-if-error-ttl`，
  默认 10 分钟），没有可沿用的值时返回 503 而不是 403；格式非法的租户标识返回 400。
- **同一事务内禁止切换租户物理路由**：事务已在一个库上取得连接后，`TenantContext.runAs` 切到另一个物理库的租户会抛出诊断异常，
  而不是在错误的库上省略租户条件。把 `runAs` 放到事务外，或让内层使用 `REQUIRES_NEW`。
- **新增时间由服务端生成**：插入时 `createdAt`、`updatedAt` 总是覆盖为当前时间。数据导入等需要保留原始时间的场景设置
  `chaos.mybatis.preserve-insert-time=true`。`chaos.mybatis.id-generator.node-allocation=STATIC` 而没有配置节点号时启动失败。
- **审计查询必须带租户**：`JdbcAuditEventRepository.find` 在上下文和查询条件都没有租户时抛出 `FORBIDDEN`，不再返回全部租户
  的数据。跨租户查询调用 `findAcrossTenants`；单租户应用设置 `chaos.audit.jdbc.query-tenant-required=false`。
- **审计脱敏范围扩大**：`totpCode`、`otpCode`、`mfaCode`、`emailCode`、`recoveryCode`、`sessionId`、`signature`、`salt` 等
  整体打码；属性名含 `phone`、`mobile`、`idCard`、`bankCard` 等的值保留前 3 后 4（`chaos.audit.sanitizer.mask-personal-identifiers=false`
  关闭）；操作日志 `reason` 中连续 7 位以上的数字打码。
- **入站 `tracestate` / `baggage` 只接受可信代理传入的值**：其余来源的值丢弃、不再向下游转发。服务间直连且依赖 baggage 透传时，
  把对端网段加入 `chaos.web.forwarding.trusted-proxies`，或设置 `chaos.web.forwarding.trust-baggage-headers=true`。
- **Feign 身份请求头只发给内网服务**：`X-User-Id`、`X-Tenant-Id` 只附加到服务发现目标；`@FeignClient(url = ...)` 指向的地址
  需要时登记到 `chaos.cloud.feign.identity-header-hosts`。
- **WebFlux `@Idempotent` 运行时生效**：标注的方法缺少幂等请求头且 `requireKey = true`（默认）时返回 400，固定 `key` 直接生效，
  且不再受 `chaos.web.idempotent.methods` 限制。此前注解只影响接口文档。
- **Nacos 动态路由目标限定协议**：只接受 `lb`、`http`、`https`、`ws`、`wss`（`chaos.gateway.nacos-routes.allowed-uri-schemes`），
  可用 `allowed-uri-hosts` 限定直连主机。
- `AttachmentResponses.inline` 只对位图、PDF、纯文本和常见音视频内嵌展示，HTML、SVG、XML 等降级为附件下载，并始终带
  `X-Content-Type-Options: nosniff`。
- `ExcelImportUploads.stage` 对空文件、缺文件名抛 `BizException`（HTTP 400），超限抛 `MaxUploadSizeExceededException`
  （HTTP 413），不再抛 `IllegalArgumentException`（HTTP 500）。
- 授权服务器 Redis 存储的 JDK 反序列化白名单由 `java.**` 收窄为实际用到的包（`java.lang`、`java.util` 及并发子包、
  `java.time`、`java.math`、`java.security`、URL / URI 等）。自定义对象图用到其他 `java.*` 子包时会被拒绝。
- 未开启两级缓存时 `@Cacheable` 的 Redis key 增加租户段（`<prefix>t:<tenantId>:<cacheName>::<key>`），升级后旧 key 不再命中，
  等待过期即可。
- JWT 撤销黑名单的保留时间在 token 剩余有效期之上增加 2 分钟，覆盖资源服务器的时钟偏差容忍。
- 验签请求的查询串包含非法百分号编码时返回 401（`malformed_query`），不再返回 503。
- `ReactiveClientCredentialsTokenProvider`：签发不足 30 秒的服务令牌被下游以 401 拒绝时不立即重新申请，避免一个配置错误的
  下游把每次调用都放大成一次令牌申请。
- **`chaos-mq` 消费端默认不再还原消息头里的租户与用户**：`chaos.mq.consumer.trusted-topics` 为空由“全部 topic 受信”改为“不信任任何 topic”，
  需要还原的消费者配置上下文签名密钥或 topic 白名单（`*` 表示全部）；不传信任策略的 `ContextRestoringMessageConsumer`、
  `ReliableMessageConsumerFactory`、`ChaosKafkaRecordInterceptor` 构造器同样改为不还原。生产模式下白名单含 `*` 时启动报告给出告警。
- 生产模式下有 Bean 使用 `DistributedJobRunner` 而没有 `DistributedLock` 时拒绝启动；单实例部署用
  `chaos.production-safety.allowed-unsafe-defaults=local-job-runner` 放行。
- `chaosMqOutboxOps`、`chaosProcessOps` 的清理请求低于保留期下限时返回 400。
- `FileTaskService.find` / `openResult` 不再把没有提交人的任务返回给匿名调用方。
- `RocketMqMessagePublisher`：`FLUSH_SLAVE_TIMEOUT`、`SLAVE_NOT_AVAILABLE` 视为已发送并记录 WARN，不再重试产生重复消息。
- 发布：`central-publishing-maven-plugin` 移到独立 profile `chaos-publish-central`；发布到 Central 使用 `-Pchaos-release,chaos-publish-central deploy`，
  发布到私服使用 `-Pchaos-release deploy -DaltDeploymentRepository=<id>::<url>`。
- 部署清单：`chaos-platform-secrets` 拆分为按服务的 5 个 Secret，可直接生效的示例 BCrypt 摘要改为非法占位值；`scripts/deploy-k8s.sh` 部署前检查 Secret 是否存在。
  示例 `docker-compose.yml` 的端口只发布到 `127.0.0.1`。
- 生产配置模板与 archetype 统一关闭 springdoc；`templates/addons/mq.yml` 推荐写库的消费者开启 `chaos.mq.consumer.inbox.enabled`。
- 基准测试不再在默认构建里断言吞吐，改由 `-Dchaos.benchmarks.min-throughput` 显式开启。
- `chaos-storage`（不兼容）：三个后端的运行期错误由 `IllegalStateException` / `UncheckedIOException` / `OSSException` 改为 `ObjectStorageException`，读取超限改为
  `IllegalArgumentException`；`FileObject.size` 一律为实际写入字节数；`MinioObjectStorageClient.stat` 返回 `ObjectStat`；`StoragePolicy` 增加
  `sniffContentType`、`allowPresignedPut` 两个组件；预签名 PUT 默认关闭，需 `chaos.storage.presigned-put-enabled=true`；本地卷保留 `.chaos-meta` /
  `.chaos-multipart` / `.chaos-tmp` 目录与 `.upload-*.tmp` 文件名，MinIO 保留 `.chaos-multipart/` 前缀，均不能作为对象键。
- **`ServiceRestClients` / `ServiceHttpClient` 的身份请求头只发给内网服务**：从请求上下文带出的 `X-User-Id`、`X-Tenant-Id`
  只发给不含 `.` 的主机名、`.svc` / `.svc.cluster.local` 域名、回环与私有网段 IP，以及 `chaos.cloud.feign.identity-header-hosts`
  登记的主机；链路请求头不变。内部服务使用完整域名时需要登记（新增 `IdentityHeaderTargets`、`setIdentityHeaderTargets`）。
- **Servlet 幂等 key 格式非法返回 400**：带了 `Idempotency-Key` 但超长、含空白或非 ASCII 时不再当作没带，与 WebFlux 一致；
  自定义 `IdempotentKeyGenerator` 不受影响。
- **格式非法的 `{bcrypt}` 客户端密钥阻止授权服务器启动**：`chaos.authorization.client.registrations.*.secret` 以 `{bcrypt}` 开头
  而不是合法摘要（占位值未替换、`$` 被 shell 展开）时启动失败，此前表现为该客户端认证全部失败。
- 生产模式下设置 `chaos.storage.sniff-content-type=false` 时启动报告给出告警。

### 新增（安全与多租户）

- `@RateLimit` 支持 `permits` + `window`（例如 `@RateLimit(permits = 5, window = "1m")`）和按接口的 `onError` 失败策略；
  WebFlux 新增 `com.chaos.web.reactive.ratelimit.RateLimit` 注解，`ReactiveRateLimiter` 新增带窗口的 `tryAcquire`。
- 租户套餐与失效广播：`RedisTenantStatusProvider` 解析描述 JSON 中的 `plan`（`code`、`name`、`expiresAt`、`quotas`、
  `features`）；状态变更后调用 `RedisTenantStatusProvider.publishInvalidation(redisTemplate, channel, tenantId)`，
  所有实例立即丢弃本地缓存（`chaos.tenant.redis-status.invalidation-enabled`、`invalidation-channel`）。
- `chaos.authorization.login-lock.global-account-lock-enabled`（默认 `true`）：关闭后密码登录不再维护不带租户的全局账号失败计数；
  `PasswordGrantAuthenticationHandler.unlock(...)` 一次清除租户键与全局键。
- `chaos.audit.sanitizer.*`：在内置规则之上追加敏感属性名；JDBC 审计落库失败或异步队列满时降级写入日志发布器；
  `JdbcAuditEventRepository.findBefore` 游标分页，`chaos.audit.jdbc.pagination` 支持 `OFFSET_FETCH` 语法。
- `chaos.web.error-status.*` 在 WebFlux 栈生效；`TraceHeaders.outgoingTrace()` / `outgoingIdentity()` 拆分链路头与身份头；
  `ChaosDynamicRoutingDataSource.evictTenantDataSource` / `evictAllTenantDataSources`；`RequestPaths` 统一歧义路径判断。
- 启动诊断新增两条：生产模式下审计只写应用日志、网关未开启鉴权前限流。
- 授权码流程 / OIDC（`chaos-authorization`，新开关默认全部关闭）：
  - 授权码换出的令牌登记到会话索引并写登录审计，按用户或租户强制下线能撤销到它们（此前不在索引里）；
    `chaos.authorization.authorization-code.kickout-enabled`（默认 `false`）控制是否参与互踢。
  - `AuthorizationEndpointPrincipalResolver` SPI：把业务系统的统一登录会话接到 `/oauth2/authorize` 与 `/connect/logout`，
    不再需要往请求属性里写安全上下文；`chaos.authorization.login-page`、`login-page-return-parameter`、`consent-page`。
  - `chaos.authorization.oidc.user-info-enabled`：`/userinfo` 可用，`OidcUserInfoClaimsCustomizer` 调整返回内容。
  - 经统一登录会话签发的 `id_token` 带 `sid`、`auth_time`、`tenantId`；`chaos.authorization.oidc.back-channel-logout.*`
    与 `OidcBackChannelLogoutService` 提供后端通道登出通知，通知地址登记在 `ClientOidcSettings.BACKCHANNEL_LOGOUT_URI`。
  - `chaos.authorization.introspection.required-scope`：只有带该作用域的客户端能调用内省端点，默认不限制。
  - `chaos.authorization.rate-limit.user-ip-trusted-clients`：名单内的客户端可以在令牌端点用 `user_ip` 代终端用户上报 IP。
  - `ChaosAuthorizationUserService.loadByUserId(tenantId, userId, authorization)` 重载与
    `AuthorizationSessionAttributes.sessionStartedAt`；`ChaosGrantAuthenticationHandler.createsSession()`（默认 `true`）。

## 4.3.0 — 2026-12-11

### 新增

- `chaos-authorization` 邮箱验证码登录（`grant_type=email_code`，参数 `email`、`code`，可选 `tenant_id` / `tenant_code`），与 password 一样：
  - 处理器默认注册，客户端在 `chaos.authorization.client.registrations.<id>.grant-types` 中声明 `email_code` 才能使用，没有声明的项目不受影响；
    `chaos.authorization.grant.default-email-enabled=false` 可整体关闭。
  - 发码端点 `POST /api/v1/auth/email/send` 随邮箱登录默认注册（自动加入放行路径），没有单独开关；发件人默认取 `spring.mail.username`。
    发码端点要求客户端认证（`client_secret_basic` / `client_secret_post`，与令牌端点相同），客户端须声明 `email_code`，
    否则返回 401 `invalid_client` / 403 `unauthorized_client`；业务后端代用户调用时用 `user_ip` 参数传入终端用户 IP。
  - 按客户端配置：`chaos.authorization.client.registrations.<id>.email.{require-captcha,from,subject,text-template}`，
    写入客户端的 `ClientSettings`（键见 `ClientCodeSettings`），随客户端持久化到 Redis / JDBC；未配置的项用全局值。
  - `EmailSender.send(EmailCodeMessage)` 收到租户、发码客户端 ID 和客户端覆盖的发件人与模板。
  - 业务在 `ChaosAuthorizationUserService` 中覆盖新增的 `loadByEmail(tenant, email)`；配置的客户端声明了 `email_code` 而没有覆盖时启动失败。
  - 投递：存在 Spring `MailSender`（`spring-boot-starter-mail` + `spring.mail.*`）时自动使用 `MailEmailSender`，
    主题与正文由 `chaos.authorization.email.subject` / `text-template` 配置（占位符 `{code}`、`{minutes}`、`{tenant}`）；
    也可注册自己的 `EmailSender`。
  - 防刷规则与短信一致：重发冷却、`chaos.authorization.rate-limit.email-send.{per-ip,per-email,global}` 配额、验证码只存 SHA-256 摘要、
    一次性消费、Redis 存储下同一验证码最多核验失败 5 次、登录失败锁定（`email:<邮箱>` 维度）。
    邮箱去空格并转小写；发码不查询邮箱是否注册，接口不泄露账号是否存在。
  - `chaos.authorization.email.require-captcha` 默认 `true`：有客户端声明 `email_code` 而没有开启图形验证码（且该客户端没有关闭 `require-captcha`）时启动失败；没有 `EmailSender` 时同样启动失败。
  - 生产模式下邮箱验证码实际在用（有客户端声明 `email_code`）且使用本地内存存储（`InMemoryEmailCodeStore`）时拒绝启动，
    需引入 `chaos-redis-starter`（存储 `RedisEmailCodeStore`）。
  - `chaos.authorization.rate-limit.login.grant-types` 默认值加入 `email_code`。
- 与渠道无关的验证码组件 `com.chaos.authorization.code`（`VerificationCodeStore`、`InMemoryVerificationCodeStore`、
  `VerificationCodeIssuer`、`VerificationCodeLoginSupport`）与 `chaos-security-redis` 的 `RedisVerificationCodeStore`；
  短信验证码改为基于它们实现，公开 API 与行为不变（`SmsCodeStore`、`InMemorySmsCodeStore`、`RedisSmsCodeStore` 改为其子类型）。

- `chaos-redis` 新增 `RedisJsonOperations`：以 JSON 存取对象的 Redis 键值操作（`set` / `setIfAbsent` / `get` / `multiGet` / `delete`），
  使用应用的 `JsonMapper`，有 `StringRedisTemplate` 或 `RedisConnectionFactory` 时自动注册；默认不加 key 前缀，服务内部 key 用 `withKeyPrefix(redisKeyPrefix)`；
  读到无法反序列化的值时按不存在处理并记录 WARN。

### 变更

- 短信验证码与 password 对齐：`DefaultSmsCodeService` 始终注册（此前只在 `sms.enabled`、发码端点或注册 `SmsSender` 时注册，
  否则使用 `RejectingSmsCodeVerifier`），客户端在 grant-types 中声明 `sms_code` 即可使用。`chaos.authorization.sms.enabled` 废弃，不再有作用。
- 生产模式下短信验证码实际在用（客户端声明 `sms_code`、开启发码端点或注册了 `SmsSender`）且使用本地内存存储
  `InMemorySmsCodeStore` 时拒绝启动（此前不检查），需引入 `chaos-redis-starter`；迁移期可用
  `chaos.production-safety.allowed-unsafe-defaults=in-memory-sms-code-store` 放行。未使用短信的授权服务器不受影响。
- 短信发码端点支持客户端认证：带客户端凭据时必须有效且客户端声明了 `sms_code`，按客户端配置
  （`registrations.<id>.sms.require-captcha`）发码，客户端 ID 通过新增的默认方法 `SmsSender.send(SmsCodeMessage)` 传给发送实现。
  不带凭据的匿名请求由新增的 `chaos.authorization.sms.allow-anonymous-send` 决定，默认 `true` 兼容旧调用方，建议关闭。
- 开启短信发码端点（`sms.send-endpoint-enabled=true`）而没有 `SmsSender`，或 `sms.require-captcha=true` 而没有开启图形验证码时，启动失败（此前在请求时才失败）。

### 不兼容变更

DDD 端口命名与门面实现位置调整（`DddArchitectureAssertions`、规范文档、代码生成器、archetype 与示例同步修改），升级时按下表重命名：

| 原来 | 现在 |
| --- | --- |
| 读端口 `application/port/*QueryRepository` | `application/port/*Queries` |
| 读端口实现 `infrastructure/persistence/repository/*QueryRepositoryImpl` | `infrastructure/persistence/query/*QueriesImpl` |
| 其他出站端口 `application/port/*Port`（如 `OrderRemotePort`） | 按职责命名，不加 `Port` 后缀（如 `OrderPlacement`） |
| 门面实现 `application/service/*FacadeImpl` | `interfaces/facade/*FacadeImpl`，只做类型转换并调用应用服务 |

- `assertLayeredArchitecture`：`application/port` 下以 `Port`、`Repository`、`Impl` 结尾的类型视为违规；
  `infrastructure/persistence/query` 只放 `*QueriesImpl`，且不得实现聚合写仓储；`interfaces/facade` 只放 `*FacadeImpl`。
- `assertCrossModuleAccessOnlyViaFacade`：`*FacadeImpl` 必须位于 `interfaces/facade`。
- `chaos generate --style ddd` 生成 `*Queries` 与 `persistence/query/*QueriesImpl`；自定义模板目录中的
  `ddd/QueryRepository.java.tpl`、`ddd/QueryRepositoryImpl.java.tpl` 需改名为 `ddd/Queries.java.tpl`、`ddd/QueriesImpl.java.tpl`。
- 架构规范新增建议：属于领域概念的协作接口（如 `PasswordHasher`）定义在所属聚合子包；跨业务包的同步写在设计文档写明理由。
- `example-mall`：库存、营销的业务逻辑移到 `InventoryApplicationService`、`PromotionApplicationService`，门面实现移到 `interfaces/facade`。

## 4.2.0 — 2026-12-11

### 变更

- `chaos.web.safe-long-serialization` 在 Servlet 栈也默认开启（此前只有 WebFlux 默认开启）：超出 JavaScript 安全整数范围
  （±(2^53−1)）的 `Long`（如雪花 ID）在响应 JSON 中输出为字符串，范围内的数值仍为数字，避免前端精度丢失。
  需要保持旧契约的项目显式配置 `chaos.web.safe-long-serialization=false`。

## 4.1.0 — 2026-12-11

### 新增

- 新模块 `chaos-ai` 与 `chaos-ai-starter`：与厂商无关的对话模型端口（`ChatModel`、`ChatModels`），支持同步、流式、工具调用与能力声明检查；
  OpenAI 兼容适配器（JDK `HttpClient`，不引入厂商 SDK）覆盖通义千问、DeepSeek、智谱、Kimi、豆包等国产模型和 vLLM、Ollama、
  Xinference 等私有化部署。统一错误码 `AI_*`（区分可重试的限流、超时、不可用），内容审核拦截映射为 `AI_CONTENT_FORBIDDEN`。
  配置 `chaos.ai.providers.*` / `chaos.ai.models.*`，业务代码按逻辑名称取模型，换厂商只改配置。
  生产模式下拒绝通过明文 HTTP 向公网地址发送 API Key。
- `chaos-ai` 接入 Claude（`type: anthropic`，基于官方 `anthropic-java`，可选依赖）：推理块通过 `ChatResponse.toMessage()`
  携带的 `ProviderPayload` 在工具调用循环中原样回放；拒答映射为 `FinishReason.CONTENT_FILTER`。
- `chaos-ai` 治理能力：`chaos.ai.models.*.fallbacks` 在限流、超时、不可用时回退到备用模型（流式仅在尚未输出时回退）；
  `chaos.ai.quota.*` 按租户、用户的每日 token 配额（有 Redisson 时 Redis 计数，进程内计数在生产模式下拒绝启动），
  超出时抛出新错误码 `AI_QUOTA_RATE_LIMITED`（429）；`mask-input` 发送前脱敏手机号、身份证号、银行卡号、邮箱及自定义规则；
  调用指标 `chaos.ai.calls` / `chaos.ai.call.duration` / `chaos.ai.tokens` 与告警 `ChaosAiCallsFailing`；
  `chaos.ai.audit.enabled` 写入 `ai.chat` 审计（不含提示词与回复）；`AiCallListener` 扩展点。
- `chaos-ai` 对话助手：`ChatAssistant`（`chaos.ai.assistants.*`）管理会话历史与工具调用循环，会话按租户、用户隔离；
  `@AiTool` 把 Bean 方法暴露为工具（参数 Schema 由方法签名生成，经代理调用），`confirm = true` 的敏感操作暂停等待用户确认；
  会话历史 `ChatMemory`（有 Redisson 时用 Redis，进程内存储在生产模式下配置了助手时拒绝启动）；
  流式输出 `chaos-web` 的 `AssistantSse` 与 `chaos-web-reactive` 的 `AssistantFlux`（`text` / `tool` / `done` / `error` 事件）。
  Claude 适配器把相邻的工具结果与用户消息合并为一条用户消息，确认被拒绝或中断后的历史仍然有效。
- `example-crm` 新增坐席助手（`/api/crm/assistant/**`）：查询客户档案、积分余额，确认后创建售后工单，工具沿用 `@RequireAccess`；
  `chaos-examples/docker-compose.yml` 新增 `ai` profile（Ollama + 模型拉取），`deploy/k8s/configmap.yaml` 新增 `AI_BASE_URL` / `AI_MODEL`。
- `chaos-ai` 集成测试：`RedisAiStoresIT`（Redis 会话历史与配额计数）、`OllamaChatModelIT`（`CHAOS_IT_OLLAMA=true` 时对接真实 Ollama）。

## 4.0.0 — 2026-12-10

不兼容版本：底座升级到 Spring Boot 4.2。升级步骤见 `docs/upgrade.md`「3.0.x → 4.0.0（Spring Boot 4.2）」。

### 依赖升级（不兼容）

- Spring Boot 3.5.16 → **4.2.0**（Spring Framework 7.1、Spring Security 7.2），Spring Cloud 2025.0.3 → **2026.0.0**，
  Spring Cloud Alibaba 2025.0.0.0 → **2025.1.0.0**。Spring Boot 3.5 已于 2026-06-30 结束开源支持。
- Jackson 2 → **Jackson 3**（`tools.jackson`），MyBatis-Plus 3.5.16 → 3.5.19（`spring-boot4-starter`），Redisson 3.50.0 → 4.8.0，
  springdoc 2.8.14 → 3.2.1，Testcontainers 1.21.4 → 2.0.5，rocketmq-spring 2.3.3 → 2.3.6，logstash-logback-encoder 8.1 → 9.0，
  nimbus-jose-jwt 9.47 → 10.11，oauth2-oidc-sdk 11.23.1 → 11.39.1，ArchUnit 1.4.1 → 1.5.1。
- BOM 不再钉 `commons-lang3` 与 `protobuf-java`，Spring Boot 4.2 已管理到安全版本；`commons-beanutils` 仍钉住。

### 适配

- 自动配置按 Boot 4 的模块拆分改用新包名：`afterName`、`@ConditionalOnClass(name=…)`、示例与 CLI 生成的 `spring.autoconfigure.exclude`
  中的旧类名全部替换（例如 `RedisAutoConfiguration` → `DataRedisAutoConfiguration`）。旧类名不会编译失败，但会让排序和排除静默失效。
- `chaos-autoconfigure` 以 optional 方式声明用到的 Boot 4 模块（`spring-boot-health`、`-restclient`、`-webclient`、`-jdbc`、`-cache`、`-mail`、
  `-micrometer-*`、`-security-oauth2-resource-server` 等）；起步依赖改用 Boot 4 的新名称（`spring-boot-starter-webmvc`、`-aspectj`、`-security-oauth2-*`）。
- 健康检查迁到 `org.springframework.boot.health`；不透明令牌内省改用 `SpringOpaqueTokenIntrospector` / `SpringReactiveOpaqueTokenIntrospector`；
  授权服务器配置类改从 Spring Security 7 的 `org.springframework.security.config` 引入；OpenFeign 解码器改用 `FeignHttpMessageConverters`。
- `DictJackson2JsonEncoder` 更名为 `DictJacksonJsonEncoder`（构造参数为 `JsonMapper`）。
- `chaos.web.max-string-length` 改用 `JsonFactoryBuilderCustomizer` 设置，保留 `spring.jackson.factory.constraints.read.*` 的其它值；
  `ServiceHttpClient` 的字符串上限通过重建映射器设置，不修改调用方实例。
- `SafeJacksonRedisSerializer` 改用 Jackson 3 内置的 `DefaultTyping.NON_FINAL_AND_RECORDS`，写入格式（`@class` 属性、类全名）与 3.0.x 相同；升级时建议在预发环境确认已有缓存可读。
- 脚手架：archetype 生成的工程补齐 `spring-boot-starter-webmvc-test` / `-webflux-test` 测试依赖。
- 错误码保持兼容：Spring Framework 7 把 413/422 改名后，`COMMON_PAYLOAD_TOO_LARGE`、`COMMON_UNPROCESSABLE_ENTITY` 仍按原名输出。
- 下游 `Result` 信封缺少 `timestamp` 时仍按 0 读取（`ServiceRestClients`、OpenFeign 解码器、`ReactiveApiResults`），
  声明返回 `DefaultApiResult<T>` 的 HTTP 接口也走框架解析；Jackson 3 默认会拒绝把缺失值赋给基本类型。
- 自动配置顺序：Boot 4 把 `@EnableWebSecurity` 与默认过滤器链从 `SecurityAutoConfiguration` 拆到 `ServletWebSecurityAutoConfiguration`，
  `ChaosSecurityAutoConfiguration` 排在它之前、`ChaosAuthorizationAutoConfiguration` 排在它之后，否则授权服务器过滤器链拿不到 `HttpSecurity`。
- Redisson 4 在 Boot 4 下生效的是 `RedissonAutoConfigurationV4`：框架自动配置的排序（`afterName`）、CLI 生成的配置和示例里的
  `spring.autoconfigure.exclude` 都从 `V2` 改为 `V4`，否则排除和排序都会静默失效。
- `ChaosSecurityAutoConfiguration` 的 opaque token 内省 Bean 移到条件化嵌套配置：Boot 4 的 `OAuth2ResourceServerProperties`
  位于单独的资源服务器模块，授权服务器类路径上没有它时不再启动失败。
- 非 Web 应用（定时任务、MQ 消费者）启动失败：启动诊断不再直接引用 Boot 4 拆到 `spring-boot-web-server` 的
  `WebServerApplicationContext`。
- 响应式服务与网关直接读取 `spring.security.oauth2.resourceserver.*`，不再依赖 `spring-boot-security-oauth2-resource-server`：
  该模块会连带引入 `spring-security-config` 并激活 Boot 默认的 `SecurityWebFilterChain`，`chaos-cloud-reactive-starter` 不引入它。
- `OptionalDependencyIsolationTest` 新增 `boot-oauth2-resource-server` 与 `boot-web-server` 两个隔离分组，覆盖 Boot 4 拆出的模块。
- 清理全部过时 API 用法（编译过时警告从 198 条降为 0）：
  - **不兼容**：`ServiceHttpClients` / `ServiceHttpClient` / `ClientCredentialsTokenProvider` 从 `RestTemplate` 迁到 `RestClient`；
    `ServiceHttpClients` 构造器改为接收 `RestClient.Builder`，`forTimeouts(...)` 返回 `RestClient`，4xx/5xx 错误体仍限制 64 KiB。
  - **不兼容**：`chaos-test-support` 的 `ChaosContainers.mysql()` / `postgresql()` 返回 Testcontainers 2 的新容器类型。
  - `@Nullable` 改用 JSpecify；Jackson 3 `JsonNode` 改用 `asString()` 等新方法；响应式与网关 opaque token 内省器改用 builder；
    Feign 默认组件改用 `DefaultErrorDecoder` 等顶层类；MinIO 预签名地址不再使用过时的 `URL(String)`。
  - Kafka 发布器通过反射识别已废弃的 `JsonSerializer`，不再在编译期引用它。
  - 唯一保留：servlet 资源服务的 opaque token 内省仍传入 `RestTemplate`（Spring Security 7.2 的 `SpringOpaqueTokenIntrospector`
    只接受 `RestOperations`），已标注并说明。
- `chaos-authorization` 显式依赖 `commons-logging`：Spring Security 7.2 的授权服务器 POM 在 `spring-core` 路径上排除了它，
  不声明会在运行时报 `NoClassDefFoundError: org/apache/commons/logging/LogFactory`。

## 3.0.0 — 2026-12-10

不兼容版本：配置键合并与多项默认行为收紧。升级前请阅读 `docs/upgrade.md`「2.0.x → 3.0.0 配置迁移」一节，其中「需要确认的行为变化」列出了逐项影响和需手工执行的索引 DDL。

### 配置合并（不兼容）

- **授权服务器 JWK 存储只保留 `chaos.authorization.jwk.*`**：删除与之同义的 `chaos.authorization.jwt.{store-type,redis-key,cache-ttl}`。此前两组键同时存在、`jwt.*` 优先，而加密密钥和迁移开关只在 `jwk.*` 下，文档模板与示例用的前缀也不一致。
  - 旧键在启动时报错并给出新键（映射表 `renamed-properties.properties` 新增 4 条），`scripts/migrate-config.py` 可直接改写；迁移说明见 `docs/upgrade.md`「2.0.x → 3.0.0 配置迁移」。
  - Java API：`ChaosAuthorizationProperties` 删除 `Jwt` 内部类与 `getJwt()` / `setJwt()`；`usesRedisJwkStore()` 只看 `jwk.store-type`。
  - `example-auth-server` 生产配置、CLI 授权服务器模板与相关文档改用 `jwk.*`；框架配置项由 412 个减到 409 个。

### 修复

- **`chaos-service` 文件任务**：执行中被超时扫描（`stale-after`）判为中断的任务，结束时不再被无条件改回 `SUCCEEDED`。此前用户按提示重新提交后，同一批数据会导入两次。
  - 所有执行期状态写入（进度、结束）改为要求库内仍是 `RUNNING`；任务已被判失败时，下一次 `progress()` 抛出内部异常终止执行，已上传的结果文件会被删除，指标 outcome 记为 `abandoned`。
  - 新增后台心跳，每分钟刷新执行中任务的更新时间，业务代码长时间不调用 `progress()` 也不会被误判为中断。
- **`chaos-core` 业务单号**：`datePattern` 含 `HH`/`mm`/`ss` 时按本地日期时间格式化。此前按 `LocalDate` 格式化，每次生成都抛 `UnsupportedTemporalTypeException`，且序号已被消耗。
- **`chaos-mq` Outbox**：一批消息逐条发送耗时超过抢占超时（`claim-timeout`）的一半时，批内剩余消息原样放回队列（不计重试次数、不改变顺序），指标 outcome 记为 `released`。此前 broker 变慢时，批内靠后的消息会被其他实例当作发送超时回收，造成重复投递并提前进入死信。
- **`chaos-web-reactive` JWT**：只有令牌本身无效（`BadJwtException`）才返回 401；JWKS 拉取失败、超时等返回 503，与网关一致。此前授权服务抖动时所有 WebFlux 服务的用户都会被“踢下线”。
- **JWKS 拉取节流（`chaos-web-reactive`、`chaos-gateway`）**：未知 `kid` 触发的 JWK Set 重新拉取加上 30 秒最短间隔、并发合并与 5 秒超时；拉取失败后 30 秒内直接失败（503）。此前 kid 随机的伪造令牌会让每个请求都访问一次授权服务器，JWKS 端点挂起时鉴权请求无限等待。`chaos-gateway` 新增 `spring-webflux`（optional）依赖。
- **`chaos-web-reactive` 服务令牌**：不带终端用户的 `client_credentials` 令牌以客户端身份认证，不再覆盖可信代理透传的租户与用户，与 Servlet 端一致。此前下游租户被清空（默认 fail-closed 下返回 403），审计中的用户变成 clientId。
- **`chaos-security-api` 动态策略缓存**：`CachingAuthorizationPolicySource` 刷新失败后 1 秒内（不超过 TTL）直接拒绝，不再访问远端；等待其他线程刷新超过 2 秒也直接拒绝。此前 Redis 变慢或宕机时，授权请求会在刷新锁上串行排队、各自再访问一次 Redis，占满 Servlet 线程池或网关的 boundedElastic 线程池。
- **`chaos-service` 号段计数器**：`JdbcSequenceStore` 的本地号段缓存按 TTL 淘汰（每分钟最多扫描一次）。此前按日/按月重置、按租户计数的规则每个周期都新增缓存项，堆内存持续增长。
- **`chaos-process`**：同一请求号被并发的另一个操作抢先使用时返回 `PROCESS_REQUEST_CONFLICT`（409），不再抛出底层唯一键异常（500）。`InMemoryProcessStore` 行为一致。
- **`chaos-web-reactive` 服务令牌申请**：`ReactiveClientCredentialsTokenProvider` 申请失败后按 1 秒起、上限 30 秒指数退避，退避期内直接失败，与 Servlet 端一致。
- **自动装配**：`traceFilter`、`accessLogFilter`、`xssFilter`、`idempotentResponseReplayFilter`、`tenantAccessServletFilter` 按 Bean 名称、`PasswordGrantAuthenticationHandler` / `SmsCodeGrantAuthenticationHandler` 按类型加 `@ConditionalOnMissingBean`，业务可以用同名或同类型 Bean 替换。此前定义同名 Bean 会因禁止覆盖而启动失败。

### 审查第 7 轮：行为变更（升级前请逐条确认）

- **`chaos-mybatis` 租户隔离**：
  - DATABASE/SCHEMA 租户只有在 `chaos.mybatis.tenant.routing-enabled=true`、当前租户确实解析出路由键且没有显式切到其他数据源时，才跳过 `tenant_id` 条件；此前只看隔离模式，未开路由时会在共享库上去掉租户条件。
  - 新增 `TenantColumnGuardInnerInterceptor`：有当前租户时，INSERT 写入或 UPDATE `SET` 的 `tenant_id` 不等于当前租户即拒绝（`FORBIDDEN`），`setSql` 等无法校验的写法同样拒绝；值为 null 时放行，由框架补全。数值型租户列按数值比较；`update(entity, wrapper)` 中 wrapper 自带的 WHERE 实体不检查。
  - 平台开通租户、数据迁移等合法的跨租户写入：在 Mapper 方法上标注 `@InterceptorIgnore(tenantLine = "true")` 放行；也可用 `chaos.mybatis.tenant.column-guard-enabled=false`（默认 `true`）整体关闭。
- **`chaos-process`**：
  - 流程定义中没有候选用户或候选角色的单人用户任务，以及既没有审批人变量也没有候选用户的会签节点，**注册时即失败**（`ChaosDiagnosticException`）；已在运行的此类任务领取返回 `PROCESS_TASK_FORBIDDEN`。
  - `saga.store=jdbc` 时 Saga 状态在独立事务（`REQUIRES_NEW`）中写入，业务事务回滚后进度仍保留，崩溃恢复可见；容器中有多个事务管理器时记录 WARN 并退回原行为。在事务内执行 Saga 时每个请求需要第二个数据库连接，启动时会提示连接池容量。
  - 新增索引 `chaos_process_task_tenant_status_ix (tenant_id, status, created_at)`，待办查询改为 `UNION ALL`（只对 id 排序分页，再取 `task_json`）。**已有库需手工建索引**，DDL 见 `process-engine.md`。
- **`chaos-mq` Kafka**：
  - 缺少 `message-id` 头时，幂等键由 record key 改为 `kafka:<topic>-<partition>@<offset>`。此前同一 key 的后续消息被当作重复丢弃，key 为 null 时消息无法消费。
  - 挂载 Chaos 拦截器的容器设置 `interceptBeforeTx=false`，拦截器异常在事务内正常回滚重投。此前开启 Kafka 事务时，拦截器异常会让本次 poll 剩余消息丢失。
- **`chaos-authorization`**：
  - 轮换模式（`reuse-refresh-tokens=false`）下，刷新成功后被替换的旧 access token 写入撤销黑名单。
  - `reuse-refresh-tokens=false` 时，同一 refresh token 的并发刷新只放行一个，其余返回 `invalid_grant` 并记审计 `AUTH_REFRESH_REPLAY`（`refreshTokenStatus=concurrent_use`）；占用存储故障时返回 `server_error`。新增 SPI 默认方法 `RefreshTokenTombstoneStore.tryClaim` / `releaseClaim` 与 Redis key `<prefix>:claim:<hash>`。
  - JWK 两阶段轮换：`rotate()` 先发布新公钥，经 `chaos.authorization.jwk.rotation-activation-delay`（默认 `cache-ttl + 30s`）后才用于签名；新密钥启用后，旧私钥在下一次加载时降级为公钥。新增 `SigningKeySource`。**轮换前所有授权服务器实例必须已升级**，否则 2.0.0 实例会因找到多把私钥而签发失败。
  - 登录锁定 key 改为 `t:<tenant>:<user>` 与 `a:<user>`（此前 tenant 为 `*` 时两类 key 重合）。**升级后现有失败计数与锁定状态重置**。
- **`chaos-security`**：
  - Servlet 资源服务拒绝不带 `exp` 的 JWT，与网关、WebFlux 一致。
  - API 签名：新增 `ApiSignatureBodyCachingFilter`（顺序 `Integer.MIN_VALUE + 10`，排在 `XssFilter` 与 `FormContentFilter` 之前，表单字段同样经过 XSS 转义；只有 POST 由框架合并请求体参数），签名的表单 POST 能读到参数，签名的 PUT/PATCH/DELETE 表单可以通过验签；验签时基础设施异常返回 503。
  - `JwtRevocationFilter` 错误响应改用统一结构（带 traceId）。
- **`chaos-gateway`**：
  - 匿名请求自选的租户记为 `SELECTED_TENANT_ID`，不再写入 `AUTHENTICATED_TENANT_ID`，不再满足灰度或 ABAC 的租户条件；访问日志和 TENANT 维度限流仍回退使用它。
  - opaque 令牌内省：无效 token 负缓存 10 秒（新增指标 outcome `negative-hit`），同一 token 并发未命中合并为一次远程调用（默认 5 秒超时）；`outcome=miss` 只在真正发起远程调用时记录。Servlet 端 `CachingOpaqueTokenIntrospector` 一致。
  - 新增 `chaos.gateway.rate-limit.pre-auth-permits-per-second`（默认 0 关闭），开启后在鉴权之前按 IP 限流（不计 OPTIONS 预检；部署在负载均衡后必须配置 `chaos.web.forwarding.trusted-proxies`）。
  - Bearer 前缀大小写不敏感；`OAuth2ClientAuthentication` 遇到非法百分号编码返回 400（此前 500）。
  - `chaos-security-api` 新增 SPI 默认方法 `AuthorizationManager.nonBlocking()`（默认 `false`）；只有框架按纯配置策略组装的决策器返回 `true`，网关对它在当前线程直接判定，不再切到 boundedElastic。
- **`chaos-web` / `chaos-web-reactive`**：
  - `TraceFilter` 也处理 ASYNC 派发：返回 `CompletableFuture` / `DeferredResult` 的接口在异步阶段能拿到 traceId、tenantId 和 userId。
  - WebFlux 限流 key 改为"用户（或 IP）+ 路由"：注解控制器按处理方法、函数式路由按路由模式（`fn:`）、未匹配的请求按归一化路径模板（`path:`，数字、UUID 等段归一为 `{id}`），`/orders/1` 与 `/orders/2` 共用一个桶；新增可替换的 `ReactiveRateLimitRouteResolver` Bean；拒绝指标的 `dimension` 标签从 `ip-path` 改为 `user` / `ip`。
  - 幂等请求体指纹覆盖完整请求体；新增 `chaos.web.idempotent.max-payload-digest-size`（默认 1MB，Servlet 与 WebFlux 共用），开启 `include-payload-digest` 时超限返回 413（Servlet 端按 `Content-Length` 提前拒绝）。此前只对前 64 KiB 求摘要。
  - 客户端断开（`AsyncRequestNotUsableException`、Tomcat `ClientAbortException`、Jetty `EofException`，或响应已提交时顶层的 broken pipe / connection reset）只记 DEBUG，不再按 500 记 ERROR；数据库、Redis、下游调用的连接断开仍按 500 处理。
  - ASYNC 派发阶段保留服务委托调用传入的租户与操作人，结束时还原进入前的 MDC。
  - 405 / 415 等错误响应带上 `Allow` / `Accept` 等协议头。
  - 参数校验失败的 `field` 只返回叶子字段名（如 `create.arg0.name` → `name`）。
- **`chaos-storage`**：允许列表为空时也拒绝 HTML、SVG、所有 `*+xml`、JS/ECMAScript、XSL 等可执行内容类型，`contentType` 为空时按对象 key 扩展名推断（新增 `StoragePolicy.allowsUpload(String, String)`）；MinIO / OSS 预签名下载默认带 `Content-Disposition: attachment`（`chaos.storage.presigned-attachment`，默认 `true`）。
- **`deploy-k8s.sh`**：部署前把各 Deployment 的 revision 与公共 ConfigMap 写入回滚点 ConfigMap `chaos-deploy-rollback`；任一步骤失败（含 `kubectl apply`）都会自动恢复，且只撤销 revision 有变化的 Deployment。`rollback` 命令使用同一回滚点，没有回滚点时拒绝执行，成功后清除；回滚未完成时回滚点带标签 `chaos.io/rollback-pending=true`，`deploy` 拒绝执行，需先成功 `rollback`。脚本可在 macOS 上运行。`release.yml` 新增 `ref-guard`；环境必须配置 Deployment branches 规则，`ref-guard` 只是兜底。

### 审查第 7 轮：修复

- **`chaos-service`**：
  - 在事务内提交的文件任务改到事务提交后才执行（回滚时删除暂存文件，指标 outcome `rolled_back`）；线程池满时任务在独立连接上标记为 FAILED（outcome `rejected`）。新增 `submitImport(..., maxInputBytes)` 重载，上传落盘时就按大小上限拒绝。
  - `TransactionMarks.markRollbackOnly()` 在内层 `REQUIRES_NEW` 事务中标记当前事务，不再误标外层模板事务；无法标记时记录 WARN。
- **`chaos-audit`**：`TransactionalAuditDeferral` 在其他同步回调的 afterCommit 中登记的成功审计不再丢失；`REQUIRES_NEW` 新事务回滚时不再留下"成功"记录。
- **`chaos-process`**：
  - 多实例并发注册同一流程定义时，内容一致视为已注册，内容不同抛 `PROCESS_DEFINITION_CONFLICT`。此前后启动的实例因唯一键冲突启动失败。
  - Saga 恢复/重试与超时扫描逐条清理并恢复线程上下文，避免租户串用。
  - 新增 `chaos.process.retention.{enabled,keep,interval,batch-size}`（默认关闭），开启后定期清理已结束的流程与 Saga 记录；每轮按批循环，直到清完或用完时间预算（间隔的一半，最多 5 分钟）。
  - 文档更正：运维端点 `retry` 不会重置重试计数。
- **`chaos-core`**：`RuleBasedFeatureFlags` 的租户或用户为 null 时视为不匹配，不再抛 NPE；`BusinessNumberGenerator` 缓存日期格式器；生产模式下未配置 `chaos.number.zone` 时启动记录 WARN。
- **`chaos-mybatis` 字段加密**：
  - 新增 v2 密文格式 `v2:<keyId>:<b64>`，AAD 绑定 `table.column`（不绑定行），通过 `EncryptedStringTypeHandler` 子类 `super("t_user", "phone")` 显式启用；v1 密文仍可解密。v2 密文不走 `plaintext-fallback`，密钥未知或载荷损坏直接报错；盲索引同步遇到 v2 密文时按表名、列名解密后计算。**低于 3.0.0 的实例无法读取 v2 密文**。
  - 生产模式下 `plaintext-fallback=true`、或盲索引密钥与数据密钥相同会被拒绝启动，放行名称 `mybatis-encryption-plaintext-fallback`、`mybatis-encryption-shared-blind-index-key`。
- **`chaos-mq` Outbox**：清理改为独立的 `PeriodicTask`（线程 `chaos-outbox-cleanup`），大批量删除时不再阻塞派发。`OutboxDispatchScheduler.start()` 不再启动清理，直接使用该类的代码需通过新 API `cleanupTask()` 自行启动。
- **`chaos-excel`**：单元格超过 32767 字符、单个 Sheet 超过 1048576 行时，抛出带 Sheet、行、列定位的 `ExcelProcessingException`（导出与模板示例单元格）；导入错误报告中的超长文本截断并标注 `…(truncated)`。
- **诊断**：`ChaosSettingMasker` 对 `keys`/`secrets`/`credentials`/`passwords`/`tokens` 下的所有子键（含环境变量写法）脱敏。此前 `/actuator/health` 会输出 `chaos.mybatis.encryption.keys.<keyId>` 的明文数据密钥。`chaosRuntime` 诊断报告缓存 1 分钟。
- **SSE 推送**：投递改用虚拟线程；单次写出超过 `max(30s, 3×心跳间隔)` 的连接被摘除并关闭（丢弃原因 `stalled`），慢客户端不再拖住其他用户的推送。
- **`chaos-http-client`**：服务令牌和 trace 拦截器排在熔断拦截器之前，申请令牌的耗时不再计入下游超时与熔断统计。
- **幂等过滤器**：请求体只在需要摘要时预读，响应只在需要回放时缓存，不再包装所有写请求。
- **`chaos-redis` 两级缓存**：修复 L1 不透明 key 索引的竞态。同一 key 被替换时，异步移除通知会短暂把它移出索引，并发的远端淘汰在这期间读取索引就会漏删 L1，留下旧值（偶发的 `TwoLevelCacheAndTemplateTest` 失败即由此引起）。
- **重复代码**：两份 `JwkSetFetchThrottle` 的核心逻辑合并到 `chaos-security-api` 的 `RemoteFetchThrottle`，网关与 WebFlux 只保留适配层。
- 框架配置项由 409 个增加到 418 个。

### 审查第 7 轮：可观测性、Python、示例与文档

- **告警与看板**（`deploy/observability`）：
  - 新增 `ChaosAuthDependencyUnavailable`（critical，鉴权依赖故障返回 503）、`ChaosRevocationCheckFailOpen`（撤销检查失败后放行）、`ChaosSagaRecoveryErrors`；`ChaosSagaCompensationFailed` 覆盖 `attempts_exhausted`、`context_undecodable`；`ChaosAuthFailureSpike` 不再计入基础设施故障。
  - 新增 Outbox 批次放回、文件任务中断（`abandoned`）、SSE 慢连接（`stalled`）、网关鉴权前限流告警；`ChaosFileTaskRejected` 提为 warning。新增"SSE 推送丢弃"面板。
  - 内省缓存命中率按 `outcome=~"hit|negative-hit"` 计算。
- **`chaos-tracing`（Python）**：
  - **默认不再采信入站的 `x-tenant-id`、`x-user-id`、`x-gray-tag`**，需要透传时显式开启 `trust_identity_headers=True` / `trust_gray_header=True`。
  - traceparent：高版本只要不少于 4 段即接受，`00` 必须恰好 4 段，`ff` 与全零 id 无效，多个不同值视为无效。
  - baggage 限制 64 条、8192 字节，值只允许可打印 ASCII；入站含非 ASCII 的 tracestate / baggage 整段丢弃。
  - gRPC：aio 与流式客户端在 RPC 结束时记录耗时；服务端拦截器支持 `context.write()` 写法、同步 handler 与同步生成器；显式 `UNKNOWN` 记为失败。WebSocket 连接绑定 trace 上下文；WSGI 保留 `wsgi.file_wrapper`。
- **示例**：
  - `example-crm`：积分发放不再接受请求体中的 `tenantId`，租户取自登录上下文；订单事件消费者跳过租户不一致的消息；审批接口改为 `/api/crm/points-approvals`（经网关可访问），总监名单由 `example.points-approval.directors` 决定，申请人不能审批自己的申请，领取和办理需带 `requestId`。
  - `example-auth-server`：新增演示账号 `manager`（`crm-manager`）、`director`（`crm-director`）；生产配置要求 `CHAOS_AUTHORIZATION_JWK_REDIS_ENCRYPTION_KEY`，`deploy/k8s/secret.yaml` 新增该键（占位值必须替换）。
  - `example-mall`：结算 Saga 改为注册的 `SagaDefinition`，`saga.store=jdbc` 下崩溃后可恢复补偿；库存按租户隔离（`InventoryFacade.availableQuantity(tenantId, sku)`）。
  - `example-order`：`LoggingMessagePublisher` 只在非生产 profile 注册；示例租户目录可通过 `example.tenants.*` 配置（k8s ConfigMap 提供）。
  - `example-gateway` 生产环境必须提供 `OAUTH2_CLIENT_SECRET`；`init-mysql.sql` 补齐审计与流程索引。
- **CLI 与代码生成**：授权服务器模板的生产配置要求 JWK 加密密钥；生成的 k8s Deployment 引用 `<app>-secrets` Secret；使用数据库的模板在生产配置中要求 `DB_URL`、`DB_USERNAME`、`DB_PASSWORD`；加密字段生成 v2 用法提示。
- **`chaos-test-support`**：`ChaosTestContext.clearAll()` 同时清理所有 `ContextPropagation` 访问器。
- **文档**：更正内省缓存、JWK 轮换、DATABASE/SCHEMA 租户跳过条件、字段加密、文件任务、指标清单等与代码矛盾的描述；新增 TenantColumnGuard 说明；`upgrade.md` 新增「2.0.x → 3.0.0 需要确认的行为变化」。

### 依赖与发布

- **传递依赖安全版本**：`chaos-dependencies` 钉住 `commons-lang3` 3.18.0（CVE-2025-48924，来自 minio）、`commons-beanutils` 1.11.0（CVE-2025-48734）与 `protobuf-java` 3.25.5（CVE-2022-3171、CVE-2024-7254），后两者来自 rocketmq-acl。
- **API 兼容门禁**：`chaos-release` profile 新增 enforcer 规则，`chaos.release.compareVersion` 与 `revision` 主版本不同（且当前不是 `X.0.0`）时在 `validate` 阶段拦截。此前发布 2.0.1 时如果忘了把基线从 1.0.1 改为 2.0.0，japicmp 会按大版本升级放行所有不兼容变更。

### 部署

- `deploy/k8s/namespace.yaml` 的 ResourceQuota 按 HPA 上限之和加滚动余量重新计算（此前 32 核 limits 只够 16 个 Pod，HPA 上限合计 44 个，高峰期发版会被配额拒绝并触发整体回滚）。
- `scripts/deploy-k8s.sh`：公共 ConfigMap 的摘要写入 Pod 模板注解 `chaos.io/config-checksum`，只改配置也会滚动；部署失败回滚时恢复部署前的 ConfigMap。
- 示例镜像 tag、archetype 与部署文档中的版本号更新为 2.0.0；`deploy/README.md` 补充生成工程所需的环境变量对照。

## 2.0.0 — 2026-12-10

### 行为变更

- **DDD 包结构统一**：代码生成器、web-service archetype、CLI 模板与示例服务统一为下面的布局，DDD 开发指南、代码生成指南和开发规范已同步：
  - `application/service/`（应用服务）、`application/port/*QueryRepository`（读端口，返回 `*Result`）；
  - `domain/model/<聚合名小写>/`（聚合根及其枚举、值对象）、`domain/repository/`（写仓储，只继承 `Repository<A, ID>`）、`domain/event/`；
  - `infrastructure/config/`（Spring 配置）、`infrastructure/persistence/repository/` 下写仓储实现 `*RepositoryImpl` 与读端口实现 `*QueryRepositoryImpl` 分开。
- **代码生成器（DDD 风格，不兼容）**：
  - 领域仓储 `*Repository` 去掉 `page(PageQuery)` 和 `deleteById`，分页与详情查询改走新生成的读端口 `*QueryRepository`（分页支持 `*PageQuery` 的筛选字段）。重新生成后需要把调用方改到读端口。
  - 聚合根生成到 `domain/model/<聚合>/`、仓储接口到 `domain/repository/`、应用服务到 `application/service/`。已有工程重新生成时会在新位置创建文件，旧文件需手工迁移或删除（保护区内容一并搬过去）。
  - 新增模板 `ddd/QueryRepository.java.tpl`、`ddd/QueryRepositoryImpl.java.tpl`，以及模板变量 `{{domainPackage}}`、`{{repositoryPackage}}`、`{{eventPackage}}`、`{{applicationServicePackage}}`、`{{portPackage}}`。
- **web-service archetype**：`TodoRepository` 继承 `Repository<Todo, String>`，列表查询移到 `application/port/TodoQueryRepository`；跨租户访问的待办按"不存在"处理。
- **CLI 模板**：`chaos create project --type multi-tenant` 生成的 `DevTenantConfiguration` 移到 `infrastructure/config`。
- **示例服务**：
  - `example-order`：`OrderRepository` 继承 `Repository<Order, Long>`（`save` 不再返回值，主键和版本号回填到原聚合）；读写实现拆成 `OrderRepositoryImpl` 与 `OrderQueryRepositoryImpl`；配置类移到 `infrastructure/config`。
  - `example-order`：`OrderStatus` 增加固定编码（等于原枚举名），`OrderPO`、`OrderResult`、`OrderResponse` 只使用字符串编码，库内数据和 REST 契约不变；架构测试禁止接口层和表映射依赖领域模型。
  - `example-mall`：聚合根移到 `domain/model/<聚合>/`；出站调用相关配置移到 `checkout/infrastructure/config/CheckoutRemoteClientConfiguration`，根包配置只保留服务级的租户状态。

### 配置精简（不兼容）

同一件事只保留一个配置键，Servlet、WebFlux 与网关共用同名键，令牌校验直接使用 Spring Boot 标准键。框架配置项从 533 个减到 412 个。
旧键不再兼容：启动时检测到映射表中的旧键（含列表 / Map 子键与环境变量写法）会抛出 `ChaosDiagnosticException`，逐条列出新键或删除说明。
完整对照表（169 条）与迁移步骤见 `docs/upgrade.md`「1.0.x → 2.0.0 配置迁移」；`scripts/migrate-config.py [--dry-run] <目录或文件>` 按同一份映射表改写 yml / properties。

- **Web**：`chaos.web.reactive.*` 并入 `chaos.web.*`（`skip-paths` → `exclude-paths`，`jackson.long-to-string` → `safe-long-serialization`）；`chaos.web.reactive.api-signature.*` → `chaos.security.api-signature.*`；`chaos.gateway.request-timing-enabled` → `chaos.web.request-timing-enabled`；`chaos.gateway.trusted-proxies` 与 `chaos.authorization.trusted-proxies` → `chaos.web.forwarding.trusted-proxies`；`chaos.tenant.servlet-filter.*` / `reactive-filter.*` → `chaos.tenant.filter.*`。
- **令牌校验**：网关、WebFlux 与 Servlet 的 `jwt.{issuer-uri,jwk-set-uri,audiences,jws-algorithms}`、`opaque-token.{introspection-uri,client-id,client-secret}` → `spring.security.oauth2.resourceserver.*`；token 类型、撤销检查、clock-skew、内省缓存与超时 → `chaos.security.token.*`；`chaos.gateway.auth-enabled` / `chaos.web.reactive.security.enabled` → `chaos.security.enabled`。
- **熔断与超时**：`chaos.cloud.resilience.*`、`chaos.gateway.resilience.*`、`chaos.web.reactive.client.resilience.*` 合并为 `chaos.resilience.*`；按服务覆盖 `chaos.resilience.services.<名称>.*`，网关按路由覆盖仍用 `chaos.gateway.resilience.rules`。`chaos.web.reactive.client.service-token.*` → `chaos.cloud.service-token.*`，`load-balanced-enabled` → `chaos.cloud.web-client.load-balanced`。
- **生产安全**：`chaos.authorization.production-safety.*` 并入 `chaos.production-safety.*`；新增 `chaos.production-safety.allowed-unsafe-defaults` 按名称逐项放行（违规信息给出放行名称），授权服务器的 `allow-*` 开关改为在此列名称。
- **授权服务器配额写成一行**：`chaos.authorization.rate-limit.<场景>.<维度>.{limit,window}` → `<场景>.<维度>: <limit>/<window>`（如 `login.per-ip: 60/1m`，`0` 表示不限），默认值不变。
- **删除的开关**：`chaos.web.reactive.enabled`、`chaos.web.reactive.client.enabled`、`chaos.gateway.jwt.validation-enabled`（改为网关 `chaos.security.enabled=false`）、`chaos.authorization.enabled`、`chaos.process.enabled`、`chaos.nacos.enabled`、`chaos.audit.operation-log-enabled`、`chaos.mybatis.optimistic-lock.enabled`、`chaos.diagnostics.web-stack-check.enabled`、`chaos.diagnostics.outbox-schema-check.enabled`（后两者并入 `chaos.diagnostics.enabled`，`startup-report.enabled` 改名为它）。
- **行为变化**：WebFlux 资源服务的 `chaos.security.enabled` 默认 `true`（原 `chaos.web.reactive.security.enabled` 默认 `false`），未配置 `jwk-set-uri` 的响应式服务需要显式关闭；网关关闭鉴权后不再要求请求携带 token。
- **Java API**：`ChaosSecurityProperties` 去掉 `jwt` / `token` / `opaqueToken`（改由 `chaos-autoconfigure` 的 `ChaosResourceServerProperties` 与 Spring Boot `OAuth2ResourceServerProperties` 承载），`JwtRevocationFilter` 构造参数改为 `TokenRevocationPolicy`；`ChaosGatewayProperties` 去掉 `authEnabled` / `trustedProxies` / `jwt` / `token` / `opaqueToken` / `requestTimingEnabled`（改为 `shared()` 返回的 `GatewaySharedSettings`）；`ChaosCloudProperties.Resilience` 移到 `ChaosResilienceProperties`；授权配额字段类型改为 `RateQuota`；`ChaosTenantProperties` 的 `servletFilter` / `reactiveFilter` 合并为 `filter`；删除 `GatewayExchangeAttributes.UNVERIFIED_BEARER`。直接引用这些类的代码需要调整。

## 1.0.1 — 2026-12-09

### 修复

- **`chaos-mq`**：JDBC Outbox 抢占时，单行载荷无法反序列化（载荷类改名或字段类型变化、JSON 损坏）不再让整个查询失败；该行按条件更新直接转入 `DEAD_LETTER`，`last_error` 记录原因，修复载荷类后可用 `replayDeadLetter` 重放。此前这一行会一直排在最前，所有实例的派发都会停住。
- **`chaos-gateway`**：`OAuth2ClientAuthentication` 过滤器要求非空请求体必须是 `application/x-www-form-urlencoded`，否则返回 400。此前 multipart 请求可以让网关和授权服务器解析出不同的 `grant_type`，从而绕过 `allowed-grant-types`。
- **`chaos-authorization`**：
  - 短信发送冷却只按手机号计算，不再包含客户端传入的 `tenant_id`（换租户即可无限发短信）。
  - 手机号统一规范化为纯数字并去掉 `00` 前缀，冷却、存储和核验都使用规范化后的号码；`SmsSender` 仍收到原始号码。
  - 密码和短信登录改为在校验凭据前原子占用尝试名额，修复并发请求同时通过锁定检查、获得远超阈值的猜测次数的问题。
  - `LoginFailureLimiter` 新增默认方法 `tryAcquireAttempt` / `releaseAttempt`：内存实现与 `RedisLoginFailureLimiter`（Lua）都已覆盖；自定义实现不覆盖时退化为原来的非原子行为。
- **`chaos-web`**：`RateLimitInterceptor` 跳过 `DispatcherType.ASYNC` 再派发。此前异步接口（`CompletableFuture` / `DeferredResult` / `Callable`）每次请求计数两次，业务已经执行成功后仍可能返回 429。

#### 数据访问（`chaos-mybatis` / `chaos-redis` / `chaos-excel`）

- **租户隔离**：修复 DATABASE/SCHEMA 模式下，`@DataSourceRoute` 显式路由到共享数据源时 `tenant_id` 条件被跳过、导致跨租户读写的问题。现在只有连接确实走当前租户自己的路由时，才跳过行级租户条件。
- **雪花 ID**：修复槽位释放或租约过期后，被时钟较慢的新实例复用而产生重复 ID 的问题。槽位新增时间戳高水位（获取、续期、关闭时写入）；新持有者本机时间没越过高水位之前不会使用该槽位。
- **缓存 key**：修复租户 ID 含 `:` 时 `TwoLevelCache`、`TenantAwareCacheKeyStrategy` 的缓存 key 跨租户冲突。租户段会转义 `%` 和 `:`；不含这两个字符的租户，key 格式不变。
- **盲索引**：修复用 `UpdateWrapper` / `LambdaUpdateWrapper` 更新加密字段时盲索引不同步的问题。现在会按 set 的值自动重算盲索引；对无法识别取值的 `setSql`、`setIncrBy` 等写法，直接拒绝执行。
- **分布式锁**：修复 `RedissonDistributedLock` 在非加锁线程调用 `LockHandle.unlock()` 时只告警不释放、看门狗永久续期的问题，改为按加锁线程 ID 释放。
- **两级缓存一致性**：
  - 回源加载期间如果发生写入、淘汰或远端失效，放弃回填旧值。
  - 失效广播发布失败或 Pub/Sub 重新订阅时，清空本地 L1（新增 `TwoLevelCacheManager.clearLocalCaches()`）。
  - 自定义对象 key 的远端淘汰改为通过索引定位，不再全量扫描 L1。
- **Excel 导出**：导出文件和导入错误报告的公式注入防护改用单元格"引号前缀"样式，不再在数据前加 `'` 改写数据。

#### 消息、流程与应用服务（`chaos-mq` / `chaos-process` / `chaos-service`）

- **Outbox**：
  - 抢占时按 `limit` 的 3 倍读取候选，被其他实例抢走的行直接跳过、继续抢占；调度器只要上一轮抢到消息就进入下一轮。修复多实例竞争时落败实例一轮只抢到 0 条、积压消化变慢的问题。
  - 入库时 `chaos-payload-type` 总是取自真实载荷类型，不再被调用方透传的同名消息头覆盖。
  - 派发实例加载不到载荷类时（例如滚动发布期间），用新增的 `RawJsonPayload` 原样透传原始 JSON，修复 JSON 序列化器把载荷二次编码成字符串的问题。
- **消息顺序**：新增顺序键消息头 `chaos-ordering-key`（`MessageEnvelope#withOrderingKey`）。Kafka 用它作 record key，RocketMQ 用它作 `syncSendOrderly` 的 hashKey。Outbox 重试不保证同一顺序键严格有序，见模块文档。
- **消费端租户信任**：新增 `chaos.mq.consumer.trust-context-headers`（默认 `true`）和 `chaos.mq.consumer.trusted-topics`（默认为空，表示全部受信；支持 `*` 前缀匹配），控制是否从消息头还原租户和用户。外部可投递的 topic 应排除在外。
- **Saga**：某一步运行失败时，先补偿失败步骤本身，与崩溃恢复的语义保持一致。新增 `SagaStep#compensateOnFailure()`（默认 `true`）。
- **分布式定时任务**：`DistributedJobRunner` 新增最短持锁时间 `chaos.job.lock.min-hold-time`（默认 `1s`，设为 `0` 关闭），修复实例间时钟偏差导致同一调度点被重复执行的问题。
- **领域事件**：在 AFTER_COMMIT 监听器里通过 `REQUIRES_NEW` 开启的新事务中发布的事件，改为在新事务提交后才发布（回滚则丢弃）。嵌套回调结束后恢复外层标记，而不是直接清除。
- **文件任务**：`FileTaskService#submitImport` 在队列已满时先拒绝、再读取上传流；复制上传文件或提交失败时删除临时文件。

#### 安全、认证与网关（`chaos-security*` / `chaos-authorization` / `chaos-gateway`）

- **JWK 加密存储**：授权服务器的 Redis JWK 存储支持 AES-256-GCM 信封加密，密钥配置项为 `chaos.authorization.jwk.redis-encryption-key`（Base64 编码的 32 字节密钥，或不少于 32 个字符的口令）。
  - 历史明文 JWKSet 在首次加载时自动迁移为密文。
  - 未配置密钥时仍以明文存储，并在启动诊断中告警。
  - 新增 `JwkSetProtector` SPI。
- **动态 ABAC 策略**：曾经加载过策略之后，如果 Redis key 被淘汰或误删，继续使用最后一次成功加载的策略并记录 ERROR，不再静默清空 DENY 规则。要清空策略，需要显式写入 `[]`。
- **登录 IP**：自定义 grant 登录时，`ip` / `user_agent` 改由服务端推导，客户端传入的同名参数不再生效。
  - 客户端 IP 经可信代理解析：新增 `chaos.authorization.trusted-proxies`，未配置时沿用 `chaos.web.forwarding.trusted-proxies`。
  - 多行 `X-Forwarded-For` 会被合并后再解析。
- **ABAC `BETWEEN`**：改为 `[下界, 上界]` 有序语义。
  - 时刻类型下界大于上界时，表示跨午夜区间（如 `["22:00","06:00"]`）。
  - 其他类型下界大于上界时，启动期报错。
  - 策略 JSON 解码时保持 `values` 的顺序。
- **网关 JWT 校验**：只有 `BadJwtException` 返回 401；JWKS 拉取失败等基础设施故障返回 503。
- **opaque token 撤销**：opaque token 也会检查撤销黑名单（优先用 `jti`，否则用 token 摘要）。`JwtRevocationFilter` 和网关 `OpaqueTokenAuthenticationGatewayFilter` 命中后返回 401，并剔除本地的 introspection 缓存。
- **平台用户登录**：租户为空的平台用户登录不再返回 500，`tenantId` 统一按空串写入令牌和响应。
- **登录互踢**：
  - 互踢改到新 token 签发并保存成功之后执行，并保留新授权；互踢失败时撤回新授权。
  - `AuthorizationKickoutService` 新增默认方法 `kickout(user, client, context, retainedAuthorizationId)`。
- **服务令牌判定**：`ServiceDelegationFilter` 与 `ServiceTokenGuard` 统一了"纯服务令牌"的判定规则（JWT 必须声明 `client_credentials`）。服务委托调用方的 `path-prefixes` 为空时不再放行所有路径。

#### Web、响应式与服务调用（`chaos-web` / `chaos-web-reactive` / `chaos-http-client` / `chaos-core` / `chaos-domain` / `chaos-gateway`）

- **X-Forwarded-For 多行**：修复只读取第一行、可被伪造的问题，Servlet、WebFlux 和网关都已修复。新增 `ForwardedClientIpResolver.joinHeaderValues`。
- **`ServiceHttpClients`**：修复 LRU 淘汰时关闭仍被调用方持有的 JDK `HttpClient` 的问题。淘汰只把客户端移出缓存，容器销毁时再统一关闭。
- **`ClientCredentialsTokenProvider`**：token 刷新失败后进入指数退避（从 1s 开始，上限 30s），授权服务故障期间调用方会快速失败。
- **SSE**：
  - 修复 `PushReplayHandler` 抛异常导致连接槽位泄漏的问题，新增 `SseConnectionRegistry.abandon(SseEmitter)`。
  - 改为每个连接一个有界队列加单写者串行投递，保证同一连接上的消息顺序；心跳按连接合并。
  - 丢弃的消息计入新指标 `chaos.push.dropped`。
- **WebFlux 幂等**：修复客户端断开导致请求取消时，幂等占位不释放的问题。
- **WebFlux MDC**：
  - 改为基于 Reactor 自动上下文传播（`ReactiveMdcThreadLocalAccessor`）。
  - 移除作用于整个 JVM 的 `Schedulers.onScheduleHook`。
  - 尊重应用显式设置的 `spring.reactor.context-propagation`。
- **WebFlux XSS**：
  - 改用 chaos-core 的 `XssSanitizer`，默认的 `REJECT` 模式检测能力更强。
  - 新增 `chaos.web.reactive.xss-mode=ESCAPE`，行为与 Servlet 栈的转义一致。
- **访问日志**：`AccessLogFilter` 对异步请求改为在异步完成时，按最终状态码和完整耗时记录。
- **幂等载荷指纹**：开启 `include-payload-digest` 后，同一幂等键携带不同载荷返回 422（`COMMON_IDEMPOTENT_PAYLOAD_MISMATCH`）。
- **`Entity.hashCode()`**：改为只依赖运行时类型，分配 ID 前后保持不变。

#### 第三轮修复

- **授权索引**：`RedisOAuth2AuthorizationService` 的租户、用户、客户端、设备维度索引改为 ZSET（`<prefix>:zidx:*`），分数是授权的过期时间，每次读写都会剔除已过期的成员。授权按 TTL 过期后，索引不再无限增长。旧版 SET 索引仍可读取，会随原有 TTL 自然过期，不需要迁移。
- **API 凭据吊销**：`RedisApiCredentialProvider` 新增 `revoke(appKey)`，写入墓碑后不会再被静态配置"复活"。`delete` 现在也写墓碑；新增 `purge` 用于物理删除，删除后恢复静态兜底。
- **WebFlux opaque token 撤销**：`ReactiveBearerAuthenticationWebFilter` 补上撤销检查，命中撤销时返回 401 并剔除本地内省缓存。新增 `JwtTokenIds.resolveFromClaims`，Servlet、网关、响应式三端共用同一套 token 标识规则。
- **ABAC 本地快照**：新增 `chaos.security.access.policy-snapshot-path` / `chaos.gateway.access.policy-snapshot-path`（默认关闭）。每次成功加载策略后写入本地快照；重启时如果 Redis key 缺失，就从快照恢复。
- **认证端点配额**：新增 `chaos.authorization.rate-limit.*`，默认启用。
  - 短信发码：每个 IP 10 次/分钟，每个手机号 10 次/小时，全局 1000 条/分钟。
  - 登录：每个 IP 60 次/分钟。
  - 图形验证码：每个 IP 30 次/分钟。
  - 超限返回 429，token 端点返回 OAuth2 错误 `rate_limited` 并带 `Retry-After`。
  - 计数优先使用分布式限流器；只有内存实现时，在生产模式下告警。
- **限流 SPI**：`RateLimitContext` 新增统计窗口 `window`（默认 1 秒），内存和 Redisson 实现都支持分钟级、小时级的长窗口。
- **延迟队列**：`DelayQueueTemplate` 改为基于 Redis ZSET 和 Lua 实现。
  - 任意实例都能消费到期元素，不再只有调用过 `offer` 的实例才能取到。
  - 新增 `poll`/`take(queue, visibilityTimeout)`、`ack`、`retry` 和 `DelayedMessage`：消息至少送达一次，在可见性超时内没有确认就会重投。
  - 原有的 `take(queue)` 保持取出即删除的语义。
  - 升级时会自动转移旧 `RDelayedQueue` 里的数据。
- **Outbox 抢占策略**：新增 `chaos.mq.outbox.claim-strategy`（`auto` / `skip-locked` / `conditional-update`）。`auto` 只在 PostgreSQL 9.5+ 上、并且存在管理同一 DataSource 的事务管理器时使用 `FOR UPDATE SKIP LOCKED`；MySQL 8+ / MariaDB 10.6+ 需显式配置 `skip-locked`（排序无法走索引时 InnoDB 会锁住整段积压，见 `chaos-mq.md`）。
- **Outbox 同键严格顺序**：给表加上可选列 `ordering_key` 后，同一顺序键下如果有更早的消息还没发完，后面的消息不会被派发；进入死信的消息不会阻塞后续消息。可用 `chaos.mq.outbox.strict-ordering=false` 关闭；没有这一列时行为不变。
- **读写分离副本健康检查**：获取连接失败的副本会在 `unhealthy-backoff`（默认 30s）内被跳过，期满后由单个请求重新探测。所有副本都不可用时，默认回退到主库（`fallback-to-primary=true`）。
- **幂等载荷指纹**：
  - 新增 `IdempotentRepository#acquire(key, ttl, fingerprint)`，加锁和指纹比较在同一个原子操作里完成，消除并发请求被误判为 422 的窗口。
  - WebFlux 新增 `chaos.web.reactive.idempotent.include-payload-digest`，语义和 Servlet 一致。
- **WebFlux SSE**：与 Servlet 对齐，慢客户端的缓冲写满后丢弃新消息并计入 `chaos.push.dropped`，不再断开连接；心跳按连接合并；修复补发流为 null 时连接槽位泄漏。

#### 第四轮修复

- **审计脱敏**：内置 JSON 脱敏器限制嵌套深度（64 层），超过时整段按敏感值掩码。此前登录失败时把用户名写成数万层 `[[[…]]]` 就会触发 `StackOverflowError`。
- **异步审计**：`AsyncAuditEventPublisher` 的工作线程遇到 `Error`（`OutOfMemoryError` 除外）只丢弃当前事件，不再退出。此前线程一旦退出不会重建，之后的审计全部被丢弃。
- **周期任务**：`PeriodicTask` 遇到 `Error`（`OutOfMemoryError` 除外）只结束本轮，不再取消后续调度。Saga 恢复、流程超时扫描、审计清理都依赖它。
- **审计查询租户隔离**：`JdbcAuditEventRepository.find()` 在当前租户非空、查询条件指定了其他租户时返回 `COMMON_FORBIDDEN`，不再照查。跨租户查询请用 `findAcrossTenants`。
- **数据变更记录**：`DataChangeInterceptor` 固定排在 `MybatisPlusInterceptor` 外层，查询修改前旧值时也会带上租户条件和数据权限。此前 `removeByIds` 混入其他租户的 ID 时，那一行的完整旧值会被写进本租户的操作日志。
- **审计字段填充**：`updatedAt` / `updatedBy` 在更新时总是刷新，不再只在为空时填充（"先查出、修改、再 `updateById`"时会停在旧值）。插入时能取到当前操作人的话，`createdBy` / `updatedBy` 总是写成当前操作人，客户端传入的值不再生效。
- **流程超时扫描**：某个任务的超时策略（例如自动完成后执行服务任务）抛异常时，只把它标记为超时、不执行策略并记录 ERROR，扫描继续处理其他任务。此前这个最早到期的任务每一轮都排在第一个，全局的超时标记和事件都停住。
- **文件任务**：任务开始执行时按状态做条件更新（`PENDING → RUNNING`）。排队期间已被超时扫描标为失败的任务不再执行，避免用户重新提交后同一批数据导入两次。`FileTaskRepository` 新增默认方法 `saveIfStatus`，JDBC 与内存实现都已覆盖为原子更新。
- **Excel 导入**：以只读方式打开暂存的 xlsx。此前 POI 关闭时会把整个文件重新压缩写回，暂存文件的大小和摘要随之改变，每次读取还多一轮解压加压缩。
- **授权服务器生产模板**：`auth-server` 的生产配置模板、archetype 和示例补上 `chaos.authorization.trusted-proxies`。
- **两级缓存失效**：失效广播的监听容器在积压中丢弃消息时清空本地 L1，不再留下脏数据。
- **Redis Pub/Sub 监听**：两级缓存失效和 SSE 推送的监听容器改为单线程、有界队列顺序投递（新增 `OrderedRedisMessageListenerContainer`）。此前默认每条消息新建一个线程，线程数无上限，同一用户的推送会乱序。
- **布隆过滤器**：`BloomFilterTemplate#mightContain` 在过滤器不存在（冷启动、Redis 被清空）时返回 `true`，并按过滤器名限频告警；新增 `isInitialized(name)`。此前返回 `false`，所有合法 ID 都会被判为不存在。
- **Schema 隔离连接归还**：PostgreSQL 用 `SHOW search_path` 记录并原样恢复完整的 search_path；恢复失败时先 `abort` 连接再归还，避免带着其他租户 Schema 的连接回到连接池。
- **BATCH 执行器下的变更记录**：`DataChangeInterceptor` 把 `BATCH_UPDATE_RETURN_VALUE` 视为已生效，`updateBatchById` 等批量写不再丢变更记录。`update(entity, wrapper)`、`delete(wrapper)`、`deleteByMap` 仍不记录，已写入类说明。
- **提交后登记的副作用**：`TransactionalSideEffects` 在外层事务的提交后阶段登记的动作不再丢失；没有真实事务时（如 `SUPPORTS`）`hasActiveTransaction()` 返回 `false`。
- **流程超时**：挂起期间到期的任务，在 `resume` 时补跑超时策略；超时自动转交后清除超时标记并按节点时限重新计时。`JdbcProcessStore#updateTask` 补上 `due_at` 列的更新。
- **Saga 恢复**：逐个实例隔离异常，一个失败不再中断整批；每次接管都计入 `attempts`，次数耗尽或上下文无法解码时转为 `COMPENSATION_FAILED` 并记录需要人工介入。
- **服务令牌**：
  - 下游返回 401 时，Feign、`ServiceHttpClient`、`ServiceRestClients` 都会让本次携带的令牌失效。
  - 新增 `ServiceTokenProvider#invalidate(String staleToken)`：只在缓存的仍是这个旧令牌时才清除，避免并发 401 引发连环刷新。
  - 等待刷新锁最多 8 秒，超时快速失败。
- **下游鉴权错误**：下游返回的 401/403 类错误码对外改为 `COMMON_BAD_GATEWAY`（502），原始错误码保留在 `RemoteServiceErrorCode#remoteCode()`。此前会原样透传给终端用户，前端可能因此把用户登出。
- **`ServiceHttpClient` 信封判定**：与 `ServiceRestClients` 共用 `ResultEnvelopes` 规则，只带 `code` 字段的普通 DTO 不再被当成失败响应。错误响应体按 `maxResponseBytes` 截断，默认错误处理器最多读 64 KiB。
- **业务单号**：`BusinessNumberRule` 在构造时校验 `date-pattern` 的粒度和定宽，防止跨天或跨月生成重复单号。
- **代码生成**：
  - DDL/JDBC 注释写入 Javadoc、字符串字面量、SpEL 和 Mapper XML 前按场景转义，不能再借注释注入代码。
  - 表名、列名转成合法的 Java 标识符；写文件前确认路径在输出目录内；`basePackage` 校验包名格式。
  - 默认作者改为当前系统用户名。
- **CLI**：项目、服务、模块名和 k8s namespace 必须是 DNS-1123 标签，包名、groupId、镜像名都做格式校验，输出路径不能越出输出目录。此前 `../x` 可以写到目录外，`--image` 可以往生成的 YAML 里注入字段。
- **发布流程**：`release.yml` 的镜像 tag 改为经环境变量传入并按正则校验，不再直接拼进 `run` 脚本。
- **k8s 参考清单**：Deployment 去掉写死的 `replicas`，交给 HPA 管理；HPA 去掉内存指标，只按 CPU 扩缩。
- **升级指南**：新增 `docs/upgrade.md`，汇总 Outbox `ordering_key` 的 `ALTER TABLE` 语句、需要覆盖的新 SPI 方法和升级前要确认的配置。
- **可选依赖隔离**：授权服务器引入了 Redis、但没有 `chaos-security-redis` 时，启动不再因 `NoClassDefFoundError: JwkSetProtector` 失败（JWK 加密改动引入的回归）。

#### 第五轮修复

- **数据权限 LIKE**：只有值首尾的 `%` 是通配符，中间的 `%`、`_` 按字面匹配，条件统一带 `ESCAPE '!'`。此前部门路径含 `_` 时会被当成单字符通配，权限范围扩大。
- **SQL 字面量**：PostgreSQL、Kingbase、openGauss、DM 等反斜杠语义取决于会话配置的数据库，数据权限值和租户 ID 含反斜杠时直接拒绝。此前在 `standard_conforming_strings=off` 时 `\'` 可以闭合字符串。
- **流程变量写入白名单**：新增 `ProcessNode#withWritableVariables`。声明后，办理任务时写入白名单外的变量返回 `PROCESS_VARIABLE_NOT_WRITABLE`（400），防止办理人改写网关条件变量（如金额）绕过审批分支。新增 `chaos.process.strict-variable-writes`（默认 `false`），开启后未声明白名单的节点不允许写入任何变量。
- **审计写入不再连累业务事务**：非 fail-fast 的 JDBC 审计在调用方事务内用保存点写入，写入失败只回滚保存点。此前在 PostgreSQL 上审计插入失败会让整个业务事务提交失败。
- **Excel 解析加固**：
  - 数字精度或指数绝对值超过 1000 视为 `#NUM!` 单元格错误，防止 `1e1000000000` 这类值耗尽 CPU 或内存。
  - 行号不是正数、超出上限或不严格递增时，整个文件报错；缺少行号时按上一行 +1。
  - `OfficeDocuments` 改为先落临时文件、基于中央目录检查后再按中央目录解析，安全检查与解析看到的条目一致。
- **HTTP 超时后的迟到响应**：`ResilientHttpRequestInterceptor` 和 Feign 包装器在调用方放弃后拿到的响应会被关闭，不再泄漏连接。
- **单实例推送**：`LocalPushRelay` 中某个订阅者抛异常不再影响其他订阅者。
- **CLI 生成的 k8s 清单**：Deployment 去掉写死的 `replicas`，交给 HPA 管理。
- **Servlet 幂等**：写指纹标记失败时释放占位。此前同一个幂等键在 TTL 内的重试都会返回 409。
- **SSE 访问日志**：`text/event-stream` 响应不再按慢请求告警，连接到期超时也不再记为失败。此前每次 SSE 断开或重连都会打一条 WARN。
- **响应式 MDC**：`chaos-cloud-reactive-starter` 加入 `context-propagation` 依赖。此前只引入这个 starter 时，切换线程后日志里的 traceId、租户、用户为空。
- **JWK 加密滚动升级**：配置 `redis-encryption-key` 后不再自动把 Redis 中已有的明文 JWKSet 改写成密文，新增 `chaos.authorization.jwk.redis-encryption-migrate`（默认 `false`）显式开启迁移。此前新实例一启动就改写，滚动升级期间旧实例签发 token 和 `/oauth2/jwks` 返回 500。
- **ABAC 策略非法时回退**：Redis 中的策略解析或校验失败（例如 BETWEEN 上下界颠倒）时，回退到上一次成功加载的策略或本地快照，并记 ERROR、累加 `invalidPolicyCount()`；两者都没有时仍拒绝访问。
- **短信失败锁定**：锁定计数按规范化后的手机号，`138-0013-8000` 与 `13800138000` 共用一个名额。
- **并发登录**：开启单会话踢出时，只撤销签发时间严格更早的授权（相同时按授权 ID），并发登录不再互相踢掉。
- **短信配额**：手机号或全局配额拒绝发送时释放冷却，不再白白占用冷却时间。
- **短信网关失败**：`SmsSender` 抛异常时释放发送冷却，用户可以立即重发。
- **授权服务可信代理诊断**：在代理之后（配置了 `server.forward-headers-strategy`）或生产模式下没有配置 `chaos.authorization.trusted-proxies` 时，启动诊断给出 WARN。
- **WebFlux XSS 拦截规则收窄**：只拦截浏览器会解析成标签的写法（`<标签名` 后跟空白、`/` 或 `>`，闭合标签，`<!`、`<?`），`q=a<b`、`x</y` 这类参数不再被 `REJECT` 模式拒绝。
- **自定义幂等仓储提示**：开启载荷指纹时，没有覆盖 `acquire(key, ttl, fingerprint)` 的仓储在启动时输出 WARN。

### 行为变更（升级前请确认）

- **数据权限 LIKE**：值中间的 `_`、`%` 改为按字面匹配；全是 `%` 的值会被拒绝。
- **反斜杠**：PostgreSQL 等数据库下，含反斜杠的数据权限值和租户 ID 会被拒绝。
- **JWK 加密**：配置 `redis-encryption-key` 后已有明文 JWKSet 不再自动加密；全部实例升级后再开启 `chaos.authorization.jwk.redis-encryption-migrate`，见 `chaos-authorization.md`。
- **ABAC BETWEEN**：上下界颠倒的策略会被拒绝。升级前请检查 Redis 中的策略；如果 Redis 和本地快照里都是颠倒的区间，重启后仍会拒绝所有受保护请求。
- **流程定义**：给已注册的流程版本加可写变量白名单，必须提升版本号，否则注册冲突。
- **Excel**：重复行号以前能通过，现在会被拒绝；超大数字报 `#NUM!` 行错误。
- **自定义 `IdempotentRepository`**：没覆盖 `acquire(key, ttl, fingerprint)` 时，"已占位、指纹未写入"的窗口内到达的相同载荷重复请求会被判为 422（应为 409）。
- **审计字段**：插入时能取到当前操作人的话，实体上已有的 `createdBy` / `updatedBy` 会被覆盖；需要保留原值的数据迁移请在没有登录上下文的线程里执行。
- **审计查询**：`JdbcAuditEventRepository.find()` 指定的租户与当前租户不一致时抛 `BizException(COMMON_FORBIDDEN)`。
- **布隆过滤器**：过滤器不存在时 `mightContain` 返回 `true`。需要区分"未初始化"的调用方请用 `isInitialized`。
- **Redis Pub/Sub**：监听容器单线程顺序投递，消息积压超过 5 秒会被丢弃并告警。
- **下游鉴权错误**：下游返回的 401/403 对调用方变为 502 `COMMON_BAD_GATEWAY`。
- **业务单号**：`date-pattern` 粒度比 `reset` 粗，或数字字段不定宽时，启动失败。
- **`ServiceHttpClient`**：只带 `code` 字段、没有 `data`/`traceId`/`message` 的响应不再当作 Result 信封。
- **流程与 Saga**：恢复挂起实例时会执行挂起期间到期任务的超时策略；超时自动转交会重新计时；Saga 每次恢复都计数，次数耗尽转为 `COMPENSATION_FAILED`。
- **`TransactionalSideEffects`**：没有真实事务时（如 `SUPPORTS`），`afterCommit` 动作立即执行，`onRollback` 被忽略。
- **CLI 与代码生成**：名称只能用小写字母、数字和 `-`；Javadoc 中的 `@`、`<` 会显示为 HTML 实体；模板变量 `tableComment` 改为转义后的值，原始字面量用新增的 `tableCommentLiteral`。
- **自定义 `FileTaskRepository`**：建议覆盖新增的 `saveIfStatus` 为条件更新，默认实现先读后写，不是原子的。
- **认证端点配额默认启用**：授权服务器部署在代理后面时，必须配置 `chaos.authorization.trusted-proxies`，否则所有请求都按代理 IP 计数，按 IP 的配额会变成全站共享一份。
- **Outbox 自动使用 `SKIP LOCKED`**：仅 PostgreSQL 且有管理同一 DataSource 的事务管理器时自动启用；想保持原来的行为，配置 `claim-strategy=conditional-update`。MySQL / MariaDB 默认仍是条件更新。
- **Outbox 不可读载荷**：载荷类能加载但 JSON 反序列化失败的消息按普通失败重试退避，超过上限再进死信并调用 `DeadLetterMessageHandler`；不再立即进死信。
- **Kafka 发送 `RawJsonPayload`**：`StringSerializer` 发 JSON 字符串、`ByteArraySerializer` 发 UTF-8 字节；开启类型头的 `JsonSerializer` 会让这条消息重试，交给能加载载荷类的实例发送。
- **Outbox 抢占事务管理器**：不再使用"唯一的事务管理器"（例如 `KafkaTransactionManager`），只接受管理同一 DataSource 的；找不到时输出 WARN 并回退到条件更新。
- **Outbox 顺序键升级**：先加 `ordering_key` 列再全量替换实例（列只在启动时探测）；Kafka record key 改为顺序键，compacted topic 或以 key 当消息 ID 的消费者需注意。
- **Outbox 同键严格顺序默认开启**：用新版建表脚本建的表带有 `ordering_key` 列，只要消息带了顺序键，就会严格按顺序派发。
- **读写分离回退主库**：所有副本都不可用时，只读事务默认回退到主库，而不是直接失败。
- **`RedisApiCredentialProvider.delete` 改为写墓碑**：要恢复静态配置兜底，请用 `purge`。
- **WebFlux opaque 模式每次请求都查撤销黑名单**：黑名单不可用时默认返回 503（fail-closed）。
- **WebFlux SSE 慢客户端不再被断开**：缓冲写满后丢弃新消息并计数，连接保持。
- **Redis 延迟队列改用新的 key 结构**：滚动升级期间，旧版本实例无法消费新格式的消息。

- **Saga 补偿**：失败步骤本身也会被补偿，补偿实现必须能处理"正向操作没有发生"的情况；不需要补偿的步骤可以让 `compensateOnFailure()` 返回 `false`。
- **ABAC 时间区间**：`BETWEEN` 原先写成 `["18:00","09:00"]` 的配置，现在表示跨夜区间。
- **服务委托配置**：启用服务委托时，任一调用方的 `path-prefixes` 为空会导致启动失败；要放行全部路径，需显式配置 `["/"]`。
- **授权服务器部署在代理后**：需要配置可信代理，否则登录记录里的 IP 是代理地址。
- **幂等载荷指纹**：开启载荷摘要时，同一幂等键携带不同载荷返回 422，不再当作新请求执行。
- **WebFlux XSS 默认 `REJECT`**：`<svg/onload=…>`、实体编码的 `javascript:` 等以前能通过的输入，现在返回 400。
- **定时任务最短持锁**：默认 `1s`，多实例下秒级或更密的任务可能跳过调度点。
- **Excel 导出**：不再在单元格内容前加 `'`。
- **自定义 SPI 实现**：
  - 自定义 `AuthorizationKickoutService` 应覆盖新增的 4 参数 `kickout`，否则可能踢掉刚签发的新会话。
  - 自定义 `MessagePublisher` 可能会收到 `RawJsonPayload` 类型的载荷。

## 1.0.0 — 2026-12-09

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
- **开发者工具（不进入运行时依赖）**：`chaos-cli`（`scripts/chaos`：11 套工程模板、代码生成、`doctor` 体检、Docker / K8s 清单）、`chaos-codegen`（DDL / JDBC 双输入、DDD / 分层双输出、生成清单防止覆盖手工代码）、`chaos-benchmarks`（核心热路径微基准，不发布）。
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
  - 覆盖率与文档门禁：全部 Java 代码模块在 `-Pchaos-coverage` 下强制满足 `70%` 指令 / `55%` 分支 JaCoCo 门槛；开启 Javadoc `doclint=all,-missing`；提供 `scripts/generate-configuration-reference.py`（从配置元数据自动生成并校验 499 项配置文档）。
  - 发布治理：`chaos-release` profile 集成 Maven Enforcer 依赖收敛、CycloneDX SBOM、`japicmp` API 兼容防空转守卫（`1.0.1+` 强制开启对比）及 Central Portal 发布配置。
  - 首版 API：流程引擎、Saga、开放接口签名、字段加密、业务单号、字典、特性开关、推送、文件任务、通知、操作日志、审计查询、消费端幂等等首版能力的公开类型标注 `@Beta`（`com.chaos.core.annotation.Beta`），后续 MINOR 版本可能调整，japicmp 不检查这些类型（清单见 `docs/release-governance.md`）。
  - 集成测试：Testcontainers 覆盖 MySQL / PostgreSQL 上的流程引擎契约、Saga 并发恢复、单号号段并发、审计查询与保留期、数据变更与字段加密，Redis 上的单号计数、推送转发与签名 nonce，以及 Kafka 端到端收发（CI `integration-test` 作业）。
  - 框架后台任务：Saga 恢复、流程超时扫描、审计保留期清理统一为 `PeriodicTask`，存在 `DistributedLock`（`chaos-redis-starter`）时每轮只有一个实例执行。
  - 发布流水线：`.github/workflows/release.yml` 构建示例镜像推送 GHCR，经 `scripts/deploy-k8s.sh` 部署并在滚动失败时自动回滚，支持手动回滚。
  - 生成工程验证：11 套 CLI 模板均生成应用启动测试（`test` profile 去掉外部中间件），`scripts/verify-generated-projects.sh` 逐一 `mvn verify`；`chaos generate api` 生成 `@FeignClient` 契约与对外 DTO。

### 四、接入时需注意的默认行为

- **可靠消息写入入口**：业务事务内注入 `OutboxPublisher`（`ReliableMessagePublisher` 只实现 `OutboxPublisher`，不实现 `MessagePublisher`），同时存在 `JdbcOperations` 与 Kafka/RocketMQ Template 时自动启动 Outbox 派发（需先执行建表脚本）。
- **幂等与分页默认值**：`@Idempotent` 默认要求携带幂等 key（缺失返回 400）；MyBatis 分页单页默认上限 `500`；租户拦截器与数据权限空条件默认 `DENY`。
- **可信代理与身份头**：`X-Forwarded-For` 与 `X-User-Id` / `X-Tenant-Id` 默认均不直接信任，须配置 `trusted-proxies`（网关剥离外部身份头后由内部按需开启 `trust-identity-headers`）。
- **生产环境切换**：生产 profile 下内存限流、内存幂等、内存流程引擎、空 JWT 撤销与开发期客户端配置会被阻断，上线前应引入 `chaos-redis-starter` 并按各 `docs/checklists/*.md` 完成配置。
- **接口租户准入**：`@RequireTenantAccess(feature = ...)` 按租户套餐配额判定；自定义策略名必须注册 `TenantAccessAuthorizer`，否则返回 403。Servlet 与 WebFlux 注解控制器均生效。
- **消息消费**：Kafka 与 RocketMQ 监听器默认还原上下文并做消费幂等，需要 `IdempotentRepository`（`chaos-redis-starter`）；不需要时设置 `chaos.mq.consumer.idempotent-enabled=false`，或用 `kafka-auto-wrap` / `rocketmq-auto-wrap` 关闭自动织入。Kafka 消息仍被其他消费者占用时每 5 秒重试，直到占位完成或到期。
- **刷新令牌**：`ChaosAuthorizationUserService` 需要覆盖 `loadByUserId` 才会在刷新时重载角色权限并拒绝已禁用账号，未覆盖时启动告警。
- **网关准入**：已认证但 token 不含租户的请求携带租户请求头时返回 403（`chaos.gateway.tenant.allow-authenticated-tenant-selection` 可放开）；token 必须带 `exp`；外部 `X-Gray-Tag` 默认剥离；登录路由代注入客户端凭据时默认不允许 `client_credentials`；路径有歧义且存在访问规则时直接拒绝。
- **方法权限**：`@Permission` / `@RequireAccess` / `@DataScope` 按运行时 Bean 类匹配，类级注解对继承的方法同样生效；`@Permission("")` 一律拒绝。动态 ABAC 策略缓存到期后拉取失败时拒绝访问。
- **生产监控**：生产模板拆分内部管理端口 `9090`，业务端口只开放 `/actuator/health/**`；Servlet 应用需放行 `/actuator/prometheus` 供内部抓取（生产模板已包含）。

### 五、能力补充说明

- **灰度路由**：网关按租户 / 用户 / 路径 / 请求头规则打标，OpenFeign、`RestClient`、`WebClient`、MQ 与 Python `chaos-tracing` 全程透传，负载均衡按 Nacos 实例元数据（默认 `chaos.gray`）优先选择灰度节点，无匹配时回退基线节点。
- **跨服务调用**：`chaos.cloud.service-token.*`（OpenFeign、`ServiceRestClients`）与 `chaos.web.reactive.client.service-token.*`（`@LoadBalanced WebClient`）支持透传用户令牌或申请 `client_credentials` 令牌；`ServiceTokenGuard` 与 `ServiceDelegationFilter` 校验服务身份；熔断与舱壁支持按服务覆盖。
- **授权服务器**：会话按租户索引并支持强制下线；刷新令牌跨实例防重放，重放时吊销整个令牌家族；支持 JDBC 多方言存储、多租户短信验证码与 `SmsSender` SPI、Redis 集群共享签名密钥热轮换。
- **WebFlux 业务栈**：响应式 JWT / Opaque 认证、租户校验、限流、幂等与响应回放（`idempotent.replay`）、开放 API 签名（`api-signature`）、字典翻译（`dict`）、SSE 推送（`push`），配置位于 `chaos.web.reactive.*`，接口契约与 Servlet 栈一致。
- **SSE 推送**：`POST /api/push/tickets` 换取一次性票据后连接，支持 `Last-Event-ID` 断线补发、连接上限与优雅停机。
- **多租户与数据**：缓存 key 默认按租户隔离；支持独立库 / Schema 动态路由；`@BlindIndex` 自动维护盲索引，`FieldReencryptionService` 分批重加密；雪花 ID 可通过 Redis 租约自动分配节点；业务单号在 MySQL 多实例并发下自动重试。
- **消息可靠性**：Outbox 支持固定与指数退避（`retry-strategy`）、死信查询 / 重放 / 归档；Kafka 消费死信可通过可选端点 `chaosMqKafkaDlt` 重放，只由当初失败的消费组处理。
- **流程与审计**：流程超时可自动取消 / 通过 / 转交；Saga 支持重试 / 结单 / 归档；`@OperationLog` 支持 `Mono`、`Flux` 与 `CompletableFuture`，以最终结果为准；事务回滚时不留下成功的审计记录。
- **运维端点**：`chaosAuthSessions`、`chaosMqOutboxOps`、`chaosMqKafkaDlt`、`chaosProcessOps`、`chaosAuditEvents`、`chaosFileTasks` 均默认关闭，只应在内部管理端口暴露。
- **部署**：提供五个示例服务的 Kubernetes 清单、网络策略、Grafana 看板与 Prometheus 告警（含慢 SQL）。
