# Configuration Reference

<!-- 本文件由 scripts/generate-configuration-reference.py 根据编译期配置元数据生成，请勿手工修改。 -->

全部 `chaos.*` 配置项的完整参考，由 `spring-configuration-metadata.json` 自动生成，与代码始终一致。
按场景挑选常用配置请先看 [Configuration Index](configuration-index.md) 和 [配置模板](templates/README.md)。

重新生成：

```bash
./mvnw -B -DskipTests compile
python3 scripts/generate-configuration-reference.py
```

## 目录

- [`chaos.ai`](#chaosai)（39 项）
- [`chaos.audit`](#chaosaudit)（20 项）
- [`chaos.authorization`](#chaosauthorization)（105 项）
- [`chaos.cloud`](#chaoscloud)（10 项）
- [`chaos.diagnostics`](#chaosdiagnostics)（4 项）
- [`chaos.feature`](#chaosfeature)（1 项）
- [`chaos.gateway`](#chaosgateway)（51 项）
- [`chaos.job`](#chaosjob)（5 项）
- [`chaos.logging`](#chaoslogging)（3 项）
- [`chaos.mq`](#chaosmq)（49 项）
- [`chaos.mybatis`](#chaosmybatis)（51 项）
- [`chaos.nacos`](#chaosnacos)（3 项）
- [`chaos.number`](#chaosnumber)（8 项）
- [`chaos.openapi`](#chaosopenapi)（7 项）
- [`chaos.process`](#chaosprocess)（20 项）
- [`chaos.production-safety`](#chaosproduction-safety)（8 项）
- [`chaos.redis`](#chaosredis)（16 项）
- [`chaos.resilience`](#chaosresilience)（9 项）
- [`chaos.security`](#chaossecurity)（36 项）
- [`chaos.service`](#chaosservice)（26 项）
- [`chaos.storage`](#chaosstorage)（16 项）
- [`chaos.tenant`](#chaostenant)（17 项）
- [`chaos.time`](#chaostime)（1 项）
- [`chaos.web`](#chaosweb)（51 项）

## chaos.ai

| 配置项 | 类型 | 默认值 | 说明 | 可选值 | 所属 artifact |
| --- | --- | --- | --- | --- | --- |
| `chaos.ai.assistants` | `Map<String,Assistant>` |  | 对话助手，key 为助手名称（字母、数字、下划线、短横线），通过 `ChatAssistants.get(name)` 获取。 |  | `chaos-autoconfigure` |
| `chaos.ai.audit.enabled` | `Boolean` | `false` | 是否把每次模型调用写入审计（动作 `ai.chat`，含模型、用量与结果，不含提示词与回复内容）。 |  | `chaos-autoconfigure` |
| `chaos.ai.default-model` | `String` |  | 默认模型名称（`models` 下的 key），`ChatModels.getDefault()` 返回它；只配置了一个模型时可以不填。 |  | `chaos-autoconfigure` |
| `chaos.ai.embeddings` | `Map<String,Embedding>` |  | 向量模型，key 为业务使用的名称，通过 `EmbeddingModels.get(name)` 获取，被知识库引用。 |  | `chaos-autoconfigure` |
| `chaos.ai.masking.rules` | `List<Rule>` |  | 自定义规则，按顺序在内置规则之后应用。 |  | `chaos-autoconfigure` |
| `chaos.ai.mcp.clients` | `Map<String,Client>` |  | 外部 MCP 服务，key 为连接名称，同时作为工具名前缀 `<名称>_<工具名>`。 |  | `chaos-autoconfigure` |
| `chaos.ai.mcp.server.allowed-clients` | `List<String>` |  | 允许连接的客户端，为空时不限制；生产环境为空会拒绝启动，确实要对任意客户端开放时具名放行 `ai-mcp-any-client`。 |  | `chaos-autoconfigure` |
| `chaos.ai.mcp.server.allowed-origins` | `List<String>` |  | 允许的浏览器来源。默认拒绝所有带 `Origin` 头的请求，桌面与服务端客户端不受影响。 |  | `chaos-autoconfigure` |
| `chaos.ai.mcp.server.confirmation-key-prefix` | `String` | `chaos:ai:confirmation:` | 待确认调用的 Redis key 前缀。 |  | `chaos-autoconfigure` |
| `chaos.ai.mcp.server.confirmation-path` | `String` |  | 用户确认接口的路径，例如 `/api/order/admin/tool-confirmations`；为空时不提供，由业务自己实现。 |  | `chaos-autoconfigure` |
| `chaos.ai.mcp.server.confirmation-ttl` | `Duration` | `10m` | 待确认调用的有效期。 |  | `chaos-autoconfigure` |
| `chaos.ai.mcp.server.delegated-clients` | `List<String>` |  | 代表用户持有令牌的客户端（智能体平台）。它们可以调用工具，但不能调用确认接口； 配置了 `confirmation-path` 时必填。 |  | `chaos-autoconfigure` |
| `chaos.ai.mcp.server.enabled` | `Boolean` | `false` | 是否启用。 |  | `chaos-autoconfigure` |
| `chaos.ai.mcp.server.max-result-chars` | `Integer` | `20000` | 单个工具结果的最大字符数，超出截断。 |  | `chaos-autoconfigure` |
| `chaos.ai.mcp.server.name` | `String` |  | 服务名称，默认取 `spring.application.name`。 |  | `chaos-autoconfigure` |
| `chaos.ai.mcp.server.path` | `String` | `/mcp` | 请求路径。 |  | `chaos-autoconfigure` |
| `chaos.ai.mcp.server.tools` | `List<String>` |  | 开放的工具名称，必须逐个列出，不支持 `*`，避免新增工具时被意外开放。 需要确认的工具不会直接执行，由发起人在业务系统内通过 `ToolConfirmations` 确认。 |  | `chaos-autoconfigure` |
| `chaos.ai.mcp.server.version` | `String` | `1.0.0` | 服务版本。 |  | `chaos-autoconfigure` |
| `chaos.ai.memory.key-prefix` | `String` | `chaos:ai:chat:` | 存储 key 前缀，完整 key 为 `前缀 + 租户:用户:助手:会话ID`。 |  | `chaos-autoconfigure` |
| `chaos.ai.memory.max-conversations` | `Integer` | `10000` | 进程内存储最多保留的会话数，超出时淘汰最久未使用的；Redis 存储忽略此项。 |  | `chaos-autoconfigure` |
| `chaos.ai.memory.max-messages` | `Integer` | `200` | 每个会话最多保存的消息数（包括工具调用与结果），超出时丢弃最早的。 |  | `chaos-autoconfigure` |
| `chaos.ai.memory.ttl` | `Duration` | `7d` | 会话最后一次写入后的保留时间。 |  | `chaos-autoconfigure` |
| `chaos.ai.models` | `Map<String,Model>` |  | 逻辑模型，key 为业务代码使用的名称（例如 `assistant`）。 |  | `chaos-autoconfigure` |
| `chaos.ai.prompts.release-cache-ttl` | `Duration` | `30s` | 数据库存储时发布信息的本地缓存时间，也是新版本生效的最长延迟。 |  | `chaos-autoconfigure` |
| `chaos.ai.prompts.store` | `PromptStore` | `config` | 存储方式。 |  | `chaos-autoconfigure` |
| `chaos.ai.prompts.templates` | `Map<String,Prompt>` |  | 配置文件中的提示词，key 为提示词名称；只用于 `store=config`。 |  | `chaos-autoconfigure` |
| `chaos.ai.providers` | `Map<String,Provider>` |  | 厂商连接，key 为连接名称，被 `models.*.provider` 引用。 |  | `chaos-autoconfigure` |
| `chaos.ai.quota.enabled` | `Boolean` | `false` | 是否启用配额。 |  | `chaos-autoconfigure` |
| `chaos.ai.quota.key-prefix` | `String` | `chaos:ai:quota:` | 计数 key 前缀。 |  | `chaos-autoconfigure` |
| `chaos.ai.quota.tenant-daily-tokens` | `Long` |  | 每个租户每天可用的 token 数，不填表示不限。 |  | `chaos-autoconfigure` |
| `chaos.ai.quota.user-daily-tokens` | `Long` |  | 每个用户每天可用的 token 数，不填表示不限。 |  | `chaos-autoconfigure` |
| `chaos.ai.quota.zone` | `ZoneId` |  | 划分自然日的时区，默认取系统时区。 |  | `chaos-autoconfigure` |
| `chaos.ai.rag.enabled` | `Boolean` | `false` | 是否启用知识库。 |  | `chaos-autoconfigure` |
| `chaos.ai.rag.iterative-scan` | `Boolean` | `true` | 是否开启 HNSW 迭代扫描，避免按权限过滤后结果不足；需要 pgvector 0.8 及以上。 |  | `chaos-autoconfigure` |
| `chaos.ai.rag.knowledge-bases` | `Map<String,Knowledge>` |  | 知识库，key 为名称，通过 `KnowledgeBases.get(name)` 获取。 |  | `chaos-autoconfigure` |
| `chaos.ai.rag.store` | `Store` | `memory` | 向量存储。`memory` 只适合开发，生产环境启动时拒绝。 |  | `chaos-autoconfigure` |
| `chaos.ai.rag.table-name` | `String` | `chaos_ai_knowledge_chunk` | pgvector 表名，支持 `schema.table`；表结构见 `db/chaos-ai-knowledge-schema-postgresql.sql`。 |  | `chaos-autoconfigure` |
| `chaos.ai.rag.tenant-required` | `Boolean` | `true` | 检索时是否必须有租户。单租户系统设为 `false`；多租户系统关闭会让没有租户的请求访问公共空间。 |  | `chaos-autoconfigure` |
| `chaos.ai.rag.unrestricted-roles` | `List<String>` |  | 可以检索租户内全部文档的角色，仍受租户隔离约束。 |  | `chaos-autoconfigure` |

## chaos.audit

| 配置项 | 类型 | 默认值 | 说明 | 可选值 | 所属 artifact |
| --- | --- | --- | --- | --- | --- |
| `chaos.audit.async.enabled` | `Boolean` | `false` | 是否异步发布审计事件。 默认关闭，保持同步写入的既有行为。 开启 `chaos.audit.jdbc.enabled=true` 落库时强烈建议开启 ： 同步模式下每次登录、每次权限拒绝都是请求线程内的一次数据库写入，扫描器批量打未授权接口 会把审计写入变成可被外部触发的放大点。 |  | `chaos-autoconfigure` |
| `chaos.audit.async.queue-capacity` | `Integer` | `10000` | 待发布事件队列容量。 队列满时丢弃新事件并计入 `chaos.audit.events{outcome="dropped"`}，绝不阻塞业务线程： 队列满说明下游已经跟不上，此时阻塞业务只会把下游故障放大成全站故障。 合规要求零丢失时应关闭异步，或改用 MQ 实现。 |  | `chaos-autoconfigure` |
| `chaos.audit.enabled` | `Boolean` | `true` | 是否启用审计事件发布；关闭后注册 Noop 发布器。 |  | `chaos-autoconfigure` |
| `chaos.audit.jdbc.application-generated-id` | `Boolean` | `false` | 是否使用 IdGenerator 分配审计主键；默认 false 保留数据库生成主键的行为。启用后必须提供 IdGenerator Bean 和 BIGINT id 列。 |  | `chaos-autoconfigure` |
| `chaos.audit.jdbc.cleanup-batch-size` | `Integer` | `1000` | 过期清理每批删除条数。 |  | `chaos-autoconfigure` |
| `chaos.audit.jdbc.cleanup-interval` | `Duration` | `1h` | 过期清理间隔。 |  | `chaos-autoconfigure` |
| `chaos.audit.jdbc.enabled` | `Boolean` | `false` | 是否启用 JDBC 审计持久化。 |  | `chaos-autoconfigure` |
| `chaos.audit.jdbc.fail-fast` | `Boolean` | `false` | 落库失败时是否直接抛出异常。 |  | `chaos-autoconfigure` |
| `chaos.audit.jdbc.independent-transaction` | `Boolean` | `true` | 是否使用 REQUIRES_NEW 保存拒绝、失败或无业务事务的审计；已有事务中的 SUCCESS 始终加入业务事务。 默认 `true`：拒绝和失败审计不随业务回滚丢失；SUCCESS 与业务共同提交或回滚。关键成功审计须同时关闭 async 并开启 fail-fast。 |  | `chaos-autoconfigure` |
| `chaos.audit.jdbc.mask-value` | `String` |  | 敏感属性脱敏占位值。 |  | `chaos-autoconfigure` |
| `chaos.audit.jdbc.pagination` | `Pagination` | `limit-offset` | 审计查询与过期清理使用的分页语法：LIMIT_OFFSET（MySQL、PostgreSQL、H2 等）或 OFFSET_FETCH（Oracle 12c+、SQL Server 2012+、DB2）。 |  | `chaos-autoconfigure` |
| `chaos.audit.jdbc.query-endpoint.enabled` | `Boolean` | `false` | 是否启用 `chaosAuditEvents` Actuator 查询端点（默认关闭）。 |  | `chaos-autoconfigure` |
| `chaos.audit.jdbc.query-tenant-required` | `Boolean` | `true` | 租户上下文和查询条件都没有租户时，JdbcAuditEventRepository.find 是否拒绝查询。默认拒绝，避免后台任务或 漏了租户解析的接口读到全部租户的审计；单租户应用可以关闭，跨租户管理端请调用 findAcrossTenants。 |  | `chaos-autoconfigure` |
| `chaos.audit.jdbc.retention` | `Duration` |  | 审计事件保留期，超过的记录由定时任务分批删除；为空表示不清理。合规要求长期保留时先归档再设置。 |  | `chaos-autoconfigure` |
| `chaos.audit.jdbc.sensitive-keywords` | `List<String>` |  | 按属性名包含匹配的敏感字段关键字（属性名去掉 `_ - .` 并转小写后匹配）。 `code`、`pin` 等短关键字按精确匹配内置处理，不要加入该列表，否则会误伤 `orderCode` 等字段。 |  | `chaos-autoconfigure` |
| `chaos.audit.jdbc.table-name` | `String` |  | 审计事件表名，支持 `table` 或 `schema.table` 格式。 |  | `chaos-autoconfigure` |
| `chaos.audit.sanitizer.additional-exact-keys` | `List<String>` |  | 追加的敏感属性名（精确匹配），适合 code、pin 这类包含匹配会误伤业务字段的短名字。 |  | `chaos-autoconfigure` |
| `chaos.audit.sanitizer.additional-personal-identifier-keywords` | `List<String>` |  | 追加的个人标识属性名关键字（包含匹配），命中后部分打码。 |  | `chaos-autoconfigure` |
| `chaos.audit.sanitizer.additional-sensitive-keywords` | `List<String>` |  | 追加的敏感属性名关键字（包含匹配，属性名去掉 _ - . 并转小写后比较），命中后整体打码。 |  | `chaos-autoconfigure` |
| `chaos.audit.sanitizer.mask-personal-identifiers` | `Boolean` | `true` | 是否对手机号、证件号、银行卡号等个人标识属性部分打码（保留前 3 位和后 4 位）。 |  | `chaos-autoconfigure` |

## chaos.authorization

| 配置项 | 类型 | 默认值 | 说明 | 可选值 | 所属 artifact |
| --- | --- | --- | --- | --- | --- |
| `chaos.authorization.access-token-ttl` | `Duration` | `2h` | access token 有效期。 |  | `chaos-authorization` |
| `chaos.authorization.authorization-code.kickout-enabled` | `Boolean` | `false` | 授权码换出令牌后是否按 `chaos.authorization.kickout` 的范围踢掉该用户的旧会话，默认不踢。 单点登录下同一个用户会依次登录多个应用，开启前确认互踢范围不会让这些应用互相踢下线。 |  | `chaos-authorization` |
| `chaos.authorization.captcha.enabled` | `Boolean` | `false` | 是否启用图形验证码端点；启用后需要 Redis 存储验证码（多实例间共享、消费后立即失效）。 |  | `chaos-authorization` |
| `chaos.authorization.captcha.height` | `Integer` | `44` | 验证码图片高度（像素），最小 36。 |  | `chaos-authorization` |
| `chaos.authorization.captcha.length` | `Integer` | `4` | 验证码字符数，最少 4 位。 |  | `chaos-authorization` |
| `chaos.authorization.captcha.path` | `String` | `/api/v1/auth/captcha` | 获取图形验证码的端点路径。 |  | `chaos-authorization` |
| `chaos.authorization.captcha.redis-key-prefix` | `String` | `chaos:authorization:captcha` | 验证码在 Redis 中的 key 前缀。 |  | `chaos-authorization` |
| `chaos.authorization.captcha.ttl` | `Duration` | `2m` | 验证码有效期。 |  | `chaos-authorization` |
| `chaos.authorization.captcha.width` | `Integer` | `128` | 验证码图片宽度（像素），最小 96。 |  | `chaos-authorization` |
| `chaos.authorization.client.id` | `String` | `chaos-client` | 默认内存客户端 ID。 |  | `chaos-authorization` |
| `chaos.authorization.client.redis-key-prefix` | `String` | `chaos:authorization:client` | Redis 客户端仓储的键前缀，仅 store-type=redis 时使用。 |  | `chaos-authorization` |
| `chaos.authorization.client.registrations` | `Map<String,ClientRegistration>` |  | 多客户端注册配置；非空时替代单客户端 id/secret/scopes 配置。 |  | `chaos-authorization` |
| `chaos.authorization.client.scopes` | `String[]` | `read, write` | 默认内存客户端 scopes。 |  | `chaos-authorization` |
| `chaos.authorization.client.secret` | `String` | `{noop}chaos-secret` | 默认内存客户端密钥。 |  | `chaos-authorization` |
| `chaos.authorization.client.store-type` | `ClientStoreType` | `memory` | 客户端仓储模式。 | `memory`, `jdbc`, `redis` | `chaos-authorization` |
| `chaos.authorization.consent-page` | `String` | `""` | 自定义授权确认页地址。为空时使用 Spring Authorization Server 自带的确认页。 确认页收到 `client_id`、`scope`、`state` 三个查询参数，确认后把表单提交回授权端点。 |  | `chaos-authorization` |
| `chaos.authorization.consent.redis-key-prefix` | `String` | `chaos:authorization:consent` | 授权同意记录在 Redis 中的 key 前缀。 |  | `chaos-authorization` |
| `chaos.authorization.consent.store-type` | `ConsentStoreType` | `auto` | OAuth2 授权同意记录的存储方式；AUTO 按 token/client 存储方式自动选择。 | `auto`, `memory`, `jdbc`, `redis` | `chaos-authorization` |
| `chaos.authorization.email.code-length` | `Integer` | `6` | 随机生成的数字验证码位数（最少 4 位）。 |  | `chaos-authorization` |
| `chaos.authorization.email.from` | `String` |  | 发件人地址（所有客户端的默认值）；为空时使用 spring.mail.username，即 SMTP 登录账号。 |  | `chaos-authorization` |
| `chaos.authorization.email.max-local-entries` | `Integer` | `10000` | 本地内存邮箱验证码存储最大条目数。 |  | `chaos-authorization` |
| `chaos.authorization.email.redis-key-prefix` | `String` | `chaos:authorization:email-code` | Redis 邮箱验证码存储 key 前缀。 |  | `chaos-authorization` |
| `chaos.authorization.email.require-captcha` | `Boolean` | `true` | 发送邮件前是否要求通过图形验证码；默认开启，防止发码接口被用来批量发信。开启时必须同时开启 chaos.authorization.captcha.enabled。 |  | `chaos-authorization` |
| `chaos.authorization.email.send-cooldown` | `Duration` | `60s` | 同一邮箱的最小重发间隔。 |  | `chaos-authorization` |
| `chaos.authorization.email.send-path` | `String` | `/api/v1/auth/email/send` | 邮箱验证码发送接口路径。 |  | `chaos-authorization` |
| `chaos.authorization.email.subject` | `String` | `登录验证码` | 内置 SMTP 投递的邮件主题模板，支持占位符 {code}、{minutes}、{tenant}。 |  | `chaos-authorization` |
| `chaos.authorization.email.text-template` | `String` | `您的登录验证码是 {code}，{minutes} 分钟内有效。如非本人操作，请忽略本邮件。` | 内置 SMTP 投递的纯文本正文模板，支持占位符 {code}、{minutes}、{tenant}。 |  | `chaos-authorization` |
| `chaos.authorization.email.ttl` | `Duration` | `5m` | 邮箱验证码有效期。 |  | `chaos-authorization` |
| `chaos.authorization.external.providers` | `Map<String,Provider>` |  | 身份源，key 为名称，对应请求参数 `provider`；账号绑定会引用它，投入使用后不要修改。 |  | `chaos-authorization` |
| `chaos.authorization.grant.default-email-enabled` | `Boolean` | `true` | 是否注册邮箱验证码登录处理器（`grant_type=email_code`）。与 password 一样默认注册，客户端在 registrations.*.grant-types 中声明 email_code 后才能使用；声明了时 ChaosAuthorizationUserService 必须实现 loadByEmail。 |  | `chaos-authorization` |
| `chaos.authorization.grant.default-password-enabled` | `Boolean` | `true` | 是否注册用户名密码登录处理器（`grant_type=password`）。客户端在 registrations.*.grant-types 中声明 password 后才能使用。 |  | `chaos-authorization` |
| `chaos.authorization.grant.default-sms-enabled` | `Boolean` | `true` | 是否注册手机号验证码登录处理器（`grant_type=sms_code`）。客户端在 registrations.*.grant-types 中声明 sms_code 后才能使用。 |  | `chaos-authorization` |
| `chaos.authorization.introspection.required-scope` | `String` | `""` | 调用内省端点的客户端必须拥有的作用域。为空时不限制，任何通过认证的客户端都能内省。 内省结果里有用户、租户、角色与权限，建议只给资源服务器、网关的客户端分配该作用域。 |  | `chaos-authorization` |
| `chaos.authorization.issuer` | `String` | `http://localhost:9000` | OAuth2 issuer 地址。 |  | `chaos-authorization` |
| `chaos.authorization.jwk.cache-ttl` | `Duration` | `1m` | Redis JWK 本地短期缓存刷新周期。 |  | `chaos-authorization` |
| `chaos.authorization.jwk.key-id` | `String` |  | JWK key id。 |  | `chaos-authorization` |
| `chaos.authorization.jwk.previous-public-keys` | `List<PreviousKey>` |  | 轮换前的旧公钥，只用于发布到 JWKS 端点和验签，不用于签发。 密钥轮换时把旧公钥放在这里保留到旧 token 全部过期（至少一个 access token TTL）， 避免切换签名密钥的瞬间所有在途 token 验签失败。 |  | `chaos-authorization` |
| `chaos.authorization.jwk.private-key-location` | `String` |  | RSA 私钥 PEM 文件路径。 |  | `chaos-authorization` |
| `chaos.authorization.jwk.public-key-location` | `String` |  | RSA 公钥 PEM 文件路径。 |  | `chaos-authorization` |
| `chaos.authorization.jwk.redis-encryption-key` | `String` |  | Redis JWK 存储的 AES-256-GCM 加密密钥（store-type=redis 时生效）。 取值为 Base64 编码的 32 字节随机密钥（推荐，`openssl rand -base64 32`），或至少 32 个字符的口令； 建议通过环境变量注入，例如 `CHAOS_AUTHORIZATION_JWK_REDIS_ENCRYPTION_KEY`。所有授权服务器实例必须相同。 配置后新建的 JWKSet 以密文写入 Redis；Redis 中已有的明文 JWKSet 默认保持明文读写（含密钥轮换）， 需要开启 `chaos.authorization.jwk.redis-encryption-migrate` 才迁移为密文。为空时保持明文存储 （兼容旧版本），启动诊断会给出告警。 |  | `chaos-authorization` |
| `chaos.authorization.jwk.redis-encryption-migrate` | `Boolean` | `false` | 是否把 Redis 中已有的明文 JWKSet 迁移为密文（需同时配置 `redis-encryption-key`），默认关闭。 滚动升级分两步：先让所有实例升级并配置相同的 `redis-encryption-key`（此时明文保持明文， 旧实例仍可读取）；全部实例完成后再开启本开关并重启，下一次加载或密钥轮换时以 CAS 原子迁移为密文。 迁移后未配置密钥的实例将无法读取 JWKSet。 |  | `chaos-authorization` |
| `chaos.authorization.jwk.redis-key` | `String` | `chaos:authorization:jwk:set` | Redis JWK 存储 key（当 store-type=redis 时生效）。 |  | `chaos-authorization` |
| `chaos.authorization.jwk.rotation-activation-delay` | `Duration` |  | Redis JWK 在线轮换时新签名密钥的启用延迟；为空时取 `cache-ttl` 加 30 秒。 轮换分两步：新密钥立即写入 Redis 并通过 `/oauth2/jwks` 发布（只用于验签），延迟到期后才用于签发。 延迟必须覆盖其他实例的本地 JWK 缓存（`cache-ttl`）与资源服务对未知 kid 的 JWKS 拉取节流（30 秒）， 否则新 token 在资源服务拿到新公钥之前会被判为签名无效。新密钥启用后，旧签名私钥在下一次加载时退化为公钥。 轮换期间集合中有两把私钥，2.0.0 及更早版本的实例会签发失败：所有实例升级完成后再轮换。 |  | `chaos-authorization` |
| `chaos.authorization.jwk.store-type` | `JwkStoreType` | `local` | JWK 存储方式：LOCAL 使用本地 PEM 或启动生成密钥；REDIS 通过 Redis 共享与动态轮换 JWK 集合。 |  | `chaos-authorization` |
| `chaos.authorization.kickout.enabled` | `Boolean` | `false` | 是否启用互踢。 |  | `chaos-authorization` |
| `chaos.authorization.kickout.max-local-sessions` | `Integer` | `10000` | 本地内存授权会话索引最多保留的会话数。 |  | `chaos-authorization` |
| `chaos.authorization.kickout.redis-key-prefix` | `String` | `chaos:authorization:kickout` | Redis 授权会话索引 key 前缀。 |  | `chaos-authorization` |
| `chaos.authorization.kickout.scope` | `Scope` | `client` | 互踢范围。 | `client`, `device`, `global` | `chaos-authorization` |
| `chaos.authorization.kickout.session-registry-type` | `SessionRegistryType` | `auto` | 授权会话索引类型。 | `auto`, `memory`, `redis` | `chaos-authorization` |
| `chaos.authorization.login-lock.enabled` | `Boolean` | `true` | 是否启用登录失败锁定。 |  | `chaos-authorization` |
| `chaos.authorization.login-lock.global-account-lock-enabled` | `Boolean` | `true` | 是否同时按不含租户的全局账号键（a:&lt;登录名&gt;）计数，默认开启。 开启时任一租户下的失败都会累计到同一个登录名上，防止攻击者每次换一个租户值绕过锁定； 代价是登录名只在租户内唯一时，所有租户的同名账号会被一起锁住。多租户 IAM 应关闭它， 并确保业务身份服务拒绝不存在的租户。 |  | `chaos-authorization` |
| `chaos.authorization.login-lock.lock-duration` | `Duration` | `15m` | 锁定时长，同时也是失败计数的统计窗口。 |  | `chaos-authorization` |
| `chaos.authorization.login-lock.max-failures` | `Integer` | `5` | 锁定前允许的连续失败次数。 |  | `chaos-authorization` |
| `chaos.authorization.login-lock.max-local-entries` | `Integer` | `100000` | 内存实现最多保留的计数条目数。 |  | `chaos-authorization` |
| `chaos.authorization.login-lock.redis-key-prefix` | `String` | `chaos:authorization:login-failure` | Redis 存储 key 前缀；存在 StringRedisTemplate 时使用 Redis 实现，否则退化为单实例内存实现。 |  | `chaos-authorization` |
| `chaos.authorization.login-page` | `String` | `""` | 统一登录页地址。浏览器未登录就访问授权端点（`/oauth2/authorize`）时带到这里，并用 `login-page-return-parameter` 指定的参数带上原授权地址（只含本服务内的路径与查询串）。 为空时不配置登录入口，保持原有行为。以 `/` 开头的本站路径会自动加入默认过滤器链的放行名单。 |  | `chaos-authorization` |
| `chaos.authorization.login-page-return-parameter` | `String` | `return_to` | 带到统一登录页时，原授权地址使用的查询参数名。 |  | `chaos-authorization` |
| `chaos.authorization.logout.enabled` | `Boolean` | `true` | 是否启用框架统一的退出登录端点。 |  | `chaos-authorization` |
| `chaos.authorization.logout.path` | `String` | `/api/v1/auth/logout` | 退出登录端点路径。 |  | `chaos-authorization` |
| `chaos.authorization.mfa.enabled` | `Boolean` | `false` | 是否启用。需要业务提供 `TotpSecretSource` 或其它 `SecondFactor` Bean。 |  | `chaos-authorization` |
| `chaos.authorization.mfa.grant-types` | `List<String>` |  | 哪些登录方式需要第二步验证。自定义的 `SecondFactorPolicy` Bean 会取代该配置。 |  | `chaos-authorization` |
| `chaos.authorization.mfa.max-attempts` | `Integer` | `5` | 一次登录最多尝试的次数。 |  | `chaos-authorization` |
| `chaos.authorization.mfa.redis-key-prefix` | `String` | `chaos:authorization:mfa` | Redis key 前缀。 |  | `chaos-authorization` |
| `chaos.authorization.mfa.ttl` | `Duration` | `5m` | 第一步通过后提交验证码的有效期。 |  | `chaos-authorization` |
| `chaos.authorization.oidc.back-channel-logout.enabled` | `Boolean` | `false` | 是否启用后端通道登出通知，默认关闭。启用后统一登录会话结束时，向登记了登出通知地址的客户端发送 `logout_token`。 |  | `chaos-authorization` |
| `chaos.authorization.oidc.back-channel-logout.logout-token-ttl` | `Duration` | `2m` | `logout_token` 的有效期。 |  | `chaos-authorization` |
| `chaos.authorization.oidc.back-channel-logout.request-timeout` | `Duration` | `5s` | 单次登出通知的连接与响应超时。 |  | `chaos-authorization` |
| `chaos.authorization.oidc.back-channel-logout.revoke-authorizations` | `Boolean` | `false` | 发送通知后是否同时撤销这些客户端在该会话下拿到的令牌，默认不撤销，由客户端收到通知后自行处理。 |  | `chaos-authorization` |
| `chaos.authorization.oidc.user-info-enabled` | `Boolean` | `false` | 是否让 `/userinfo` 端点可用：为它配置访问令牌校验，并按登录用户返回 claims。 默认关闭，关闭时该端点与之前一样对所有请求返回 401。 |  | `chaos-authorization` |
| `chaos.authorization.permit-all-paths` | `List<String>` |  | 授权服务器默认安全链（非 OAuth2 协议端点）额外放行的匿名访问路径列表。 默认已包含 `/login`、`/error`、`/actuator/health/**` 以及按开关启用的验证码、退出登录、短信发码路径； 业务若需在内网暴露 `/actuator/prometheus`、`/actuator/info` 或自定义公开接口，可通过本配置项显式追加。 |  | `chaos-authorization` |
| `chaos.authorization.rate-limit.captcha.global` | `RateQuota` | `0` | 全站创建配额（如 `2000/1m`），默认 `0` 关闭。 |  | `chaos-authorization` |
| `chaos.authorization.rate-limit.captcha.per-ip` | `RateQuota` | `30/1m` | 单个客户端 IP 的创建配额，格式 `<次数>/<窗口>`，默认 `30/1m`；`0` 关闭。 |  | `chaos-authorization` |
| `chaos.authorization.rate-limit.email-send.global` | `RateQuota` |  | 全站发送配额，默认 `1000/1m`，防止发信账号被刷到限额或进入垃圾邮件名单；`0` 关闭。 |  | `chaos-authorization` |
| `chaos.authorization.rate-limit.email-send.per-email` | `RateQuota` |  | 单个邮箱的发送配额，默认 `10/1h`（另有 `chaos.authorization.email.send-cooldown` 重发冷却）；`0` 关闭。 |  | `chaos-authorization` |
| `chaos.authorization.rate-limit.email-send.per-ip` | `RateQuota` |  | 单个客户端 IP 的发送配额，格式 `<次数>/<窗口>`，默认 `10/1m`；`0` 关闭。 |  | `chaos-authorization` |
| `chaos.authorization.rate-limit.enabled` | `Boolean` | `true` | 是否启用认证端点配额。 |  | `chaos-authorization` |
| `chaos.authorization.rate-limit.fail-open` | `Boolean` | `true` | 限流后端故障（例如 Redis 不可用）时是否放行；默认放行并记录告警，避免限流组件故障导致全员无法登录。 |  | `chaos-authorization` |
| `chaos.authorization.rate-limit.login.global` | `RateQuota` | `0` | 全站登录请求配额（如 `5000/1m`），默认 `0` 关闭：全局登录配额本身可被攻击者耗尽而拒绝所有正常用户，按容量规划谨慎开启。 |  | `chaos-authorization` |
| `chaos.authorization.rate-limit.login.grant-types` | `List<String>` |  | 受配额约束的 grant_type，默认包含全部内置登录方式与两步验证。 |  | `chaos-authorization` |
| `chaos.authorization.rate-limit.login.per-ip` | `RateQuota` | `60/1m` | 单个客户端 IP 的登录请求配额，格式 `<次数>/<窗口>`，默认 `60/1m`；`0` 关闭。 |  | `chaos-authorization` |
| `chaos.authorization.rate-limit.max-local-keys` | `Integer` | `100000` | 退化为本地内存限流时最多保留的计数 key 数。 |  | `chaos-authorization` |
| `chaos.authorization.rate-limit.redis-key-prefix` | `String` | `chaos:authorization:rate-limit` | 未注册 RateLimiter Bean 且存在 StringRedisTemplate 时，Redis 计数 key 的前缀。 |  | `chaos-authorization` |
| `chaos.authorization.rate-limit.sms-send.global` | `RateQuota` | `1000/1m` | 全站发送配额，默认 `1000/1m`，防止短信费用被刷爆；按业务量调整或设为 `0` 关闭。 |  | `chaos-authorization` |
| `chaos.authorization.rate-limit.sms-send.per-ip` | `RateQuota` | `10/1m` | 单个客户端 IP 的发送配额，格式 `<次数>/<窗口>`，默认 `10/1m`；`0` 关闭。 |  | `chaos-authorization` |
| `chaos.authorization.rate-limit.sms-send.per-mobile` | `RateQuota` | `10/1h` | 单个手机号的发送配额，默认 `10/1h`（另有 `chaos.authorization.sms.send-cooldown` 重发冷却）；`0` 关闭。 |  | `chaos-authorization` |
| `chaos.authorization.rate-limit.user-ip-trusted-clients` | `List<String>` |  | 可以用 `user_ip` 参数代终端用户上报 IP 的客户端 ID。名单内的客户端（通常是代用户调用令牌端点的 业务系统后端）传入的 `user_ip` 会作为登录 IP，用于按 IP 的配额、登录上下文与审计； 名单外的客户端传入时忽略。为空时令牌端点不接受 `user_ip`。 |  | `chaos-authorization` |
| `chaos.authorization.refresh-token-ttl` | `Duration` | `30d` | refresh token 有效期。 |  | `chaos-authorization` |
| `chaos.authorization.refresh-token.audit-replay-enabled` | `Boolean` | `true` | 检测到重放嫌疑时是否写入审计。 |  | `chaos-authorization` |
| `chaos.authorization.refresh-token.max-local-tombstones` | `Integer` | `10000` | 本地内存重放墓碑最多保留的条目数。 |  | `chaos-authorization` |
| `chaos.authorization.refresh-token.redis-key-prefix` | `String` | `chaos:authorization:refresh-tombstone` | 已轮换 refresh token 重放墓碑在 Redis 中的 key 前缀。 |  | `chaos-authorization` |
| `chaos.authorization.refresh-token.security-enabled` | `Boolean` | `true` | 是否启用 refresh token 安全增强。 |  | `chaos-authorization` |
| `chaos.authorization.reuse-refresh-tokens` | `Boolean` | `false` | 是否复用 refresh token。 |  | `chaos-authorization` |
| `chaos.authorization.session-endpoint.enabled` | `Boolean` | `false` | 是否暴露 `chaosAuthSessions` Actuator 会话查询与强制下线端点，默认关闭。 |  | `chaos-authorization` |
| `chaos.authorization.sms.allow-anonymous-send` | `Boolean` | `true` | 短信发码接口是否接受不带客户端凭据的匿名请求（默认 `true`，兼容 4.3.0 之前的调用方式）。 建议关闭：关闭后调用方必须像令牌端点一样用 client_secret_basic / client_secret_post 认证， 且客户端声明了 sms_code，发码按该客户端的配置执行。 |  | `chaos-authorization` |
| `chaos.authorization.sms.code-length` | `Integer` | `6` | 随机生成的数字验证码位数（最少 4 位）。 |  | `chaos-authorization` |
| `chaos.authorization.sms.enabled` | `Boolean` | `false` | **已废弃**。4.3.0 起没有作用：短信验证码服务与 password 一样始终注册，客户端在 grant-types 中声明 sms_code 即可使用。 |  | `chaos-authorization` |
| `chaos.authorization.sms.max-local-entries` | `Integer` | `10000` | 本地内存短信验证码存储最大条目数。 |  | `chaos-authorization` |
| `chaos.authorization.sms.redis-key-prefix` | `String` | `chaos:authorization:sms-code` | Redis 短信验证码存储 key 前缀。 |  | `chaos-authorization` |
| `chaos.authorization.sms.require-captcha` | `Boolean` | `false` | 发送短信前是否强制要求通过图形验证码挑战。 |  | `chaos-authorization` |
| `chaos.authorization.sms.send-cooldown` | `Duration` | `60s` | 同一租户 + 手机号的最小重发间隔冷却时长。 |  | `chaos-authorization` |
| `chaos.authorization.sms.send-endpoint-enabled` | `Boolean` | `false` | 是否暴露内置短信验证码发送 HTTP 接口（默认关闭）。 |  | `chaos-authorization` |
| `chaos.authorization.sms.send-path` | `String` | `/api/v1/auth/sms/send` | 短信验证码发送接口路径。 |  | `chaos-authorization` |
| `chaos.authorization.sms.ttl` | `Duration` | `5m` | 短信验证码有效期。 |  | `chaos-authorization` |
| `chaos.authorization.token.redis-key-prefix` | `String` | `chaos:authorization` | Redis token 模式下使用的 key 前缀。 |  | `chaos-authorization` |
| `chaos.authorization.token.type` | `TokenType` | `jwt` | token 类型，JWT 为自包含 token，REDIS 为引用 token。 | `jwt`, `redis` | `chaos-authorization` |

## chaos.cloud

| 配置项 | 类型 | 默认值 | 说明 | 可选值 | 所属 artifact |
| --- | --- | --- | --- | --- | --- |
| `chaos.cloud.feign.identity-header-hosts` | `List<String>` |  | 除服务发现目标外，还允许接收身份请求头（X-User-Id、X-Tenant-Id）的目标主机，对 Feign 客户端和 ServiceRestClients 创建的客户端同时生效。主机名不含端口；以 . 开头表示域名后缀，例如 .corp.example.com。 @FeignClient(url = ...) 指向的其他地址只带链路请求头；ServiceRestClients 另外把不含 . 的主机名、 .svc / .svc.cluster.local 域名和回环、私有网段 IP 视为服务发现目标。 |  | `chaos-autoconfigure` |
| `chaos.cloud.feign.unwrap-result` | `Boolean` | `true` | 是否自动解包服务端 Result/ApiResult 信封，并在业务错误码非成功时翻译为 BizException。 |  | `chaos-autoconfigure` |
| `chaos.cloud.gray.enabled` | `Boolean` | `true` | 是否启用基于 `X-Gray-Tag` 请求头与请求上下文的灰度实例优先负载均衡。 |  | `chaos-autoconfigure` |
| `chaos.cloud.gray.metadata-key` | `String` |  | 服务注册实例元数据中标识灰度版本的键名。为空时自动沿用 `NacosConventions#grayMetadataKey()` 或默认值 `chaos.gray`。 |  | `chaos-autoconfigure` |
| `chaos.cloud.service-token.auth-server-url` | `String` | `""` | 授权服务地址（不含 `/oauth2/token`），`client-credentials` 模式必填。 |  | `chaos-autoconfigure` |
| `chaos.cloud.service-token.client-id` | `String` | `""` | 服务客户端标识，`client-credentials` 模式必填。 |  | `chaos-autoconfigure` |
| `chaos.cloud.service-token.client-secret` | `String` | `""` | 服务客户端密钥，`client-credentials` 模式必填，应通过环境变量注入。 |  | `chaos-autoconfigure` |
| `chaos.cloud.service-token.mode` | `ServiceTokenMode` | `none` | 令牌模式：`none` 不附加；`relay` 透传当前用户令牌；`client-credentials` 申请本服务令牌。 |  | `chaos-autoconfigure` |
| `chaos.cloud.service-token.scope` | `String` | `""` | 申请的 OAuth2 scope，多个以空格分隔；为空时由授权服务决定。 |  | `chaos-autoconfigure` |
| `chaos.cloud.web-client.load-balanced` | `Boolean` | `true` | 存在 Spring Cloud LoadBalancer 时是否自动提供带链路透传、服务令牌与熔断治理的 `@LoadBalanced WebClient.Builder`（Bean 名 `loadBalancedWebClientBuilder`）。 |  | `chaos-autoconfigure` |

## chaos.diagnostics

| 配置项 | 类型 | 默认值 | 说明 | 可选值 | 所属 artifact |
| --- | --- | --- | --- | --- | --- |
| `chaos.diagnostics.enabled` | `Boolean` | `true` | 是否启用启动诊断：启动报告、Web 运行栈混用检查（Servlet 与 WebFlux 模块同时出现时阻断启动） 与 JDBC outbox 表结构检查，默认开启。旧配置键检查与 `chaosRuntime` 健康组件不受此开关影响。 |  | `chaos-autoconfigure` |
| `chaos.diagnostics.runtime-health.include-configuration-details` | `Boolean` | `true` | 是否采集 YAML 最终生效配置、系统环境变量和 JVM 系统属性，默认开启。 这些明细不写入启动日志，只通过 Actuator 的 `chaosRuntime` 健康组件返回，且所有值 在进入健康详情前统一脱敏。对运行环境信息披露有严格限制时可关闭；应用类型、实际端口和完整 端点 URL 不受此开关影响。 |  | `chaos-autoconfigure` |
| `chaos.diagnostics.startup-report.identifiers` | `Map<String,String>` |  | 追加到启动报告抬头的自定义标识（如版本号、构建号、机房），按声明顺序渲染，默认为空。 中文等非「小写字母/数字/短横线」的 key 必须写成 `"[中文]"`，否则宽松绑定会剥掉这些字符 导致绑定失败。运行期才知道的值（hostname、Pod 名）改用 `ChaosStartupIdentifierContributor` Bean，同名 key 以配置为准。值按与其他配置相同的规则脱敏。详见 docs/diagnostics.md。 |  | `chaos-autoconfigure` |
| `chaos.diagnostics.startup-report.level` | `ReportLevel` | `info` | 启动报告的日志级别：INFO 或 DEBUG；设为 DEBUG 时只在开启 debug 日志后可见。 |  | `chaos-autoconfigure` |

## chaos.feature

| 配置项 | 类型 | 默认值 | 说明 | 可选值 | 所属 artifact |
| --- | --- | --- | --- | --- | --- |
| `chaos.feature.flags` | `Map<String,FeatureRule>` |  | 功能开关规则：功能名 → 规则（enabled、tenants、users、percentage）。未配置的功能视为关闭。 |  | `chaos-autoconfigure` |

## chaos.gateway

| 配置项 | 类型 | 默认值 | 说明 | 可选值 | 所属 artifact |
| --- | --- | --- | --- | --- | --- |
| `chaos.gateway.access.admin-roles` | `List<String>` |  | 具备这些角色时直接放行（超级管理员）。默认 platform:super-admin；4.4.0 之前默认 admin， 容易和业务自建角色撞名，仍要使用时请显式配置。 |  | `chaos-gateway` |
| `chaos.gateway.access.admin-tenant-ids` | `List<String>` |  | 超级管理员角色只对这些租户的用户生效（通常是平台租户）。为空时取 chaos.tenant.platform-tenant-id； 两者都没配置则不限制租户。 |  | `chaos-gateway` |
| `chaos.gateway.access.combining-algorithm` | `PolicyCombiningAlgorithm` | `deny-overrides` | policies 之间的合并算法；配置策略与 RBAC 之间恒为拒绝优先。 | `deny-overrides`, `allow-overrides`, `first-applicable` | `chaos-gateway` |
| `chaos.gateway.access.enabled` | `Boolean` | `false` | 是否启用网关粗粒度鉴权；默认关闭，避免升级后原有路由突然 403。 |  | `chaos-gateway` |
| `chaos.gateway.access.policies` | `List<AccessPolicyProperties>` |  | ABAC 策略，属性引用可用 subject.*、resource.*、environment.*（含 clientIp、http.method、http.path、time、dayOfWeek、epochMillis）。 |  | `chaos-gateway` |
| `chaos.gateway.access.policy-cache-ttl` | `Duration` | `30s` | 远端策略的本地缓存时长，默认 30 秒。 |  | `chaos-gateway` |
| `chaos.gateway.access.policy-redis-key` | `String` | `chaos:security:access:policies` | 远端策略在 Redis 中的 key，值为与 policies 结构一致的 JSON 数组。 |  | `chaos-gateway` |
| `chaos.gateway.access.policy-snapshot-path` | `String` |  | 远端策略的本地快照文件路径（如 /var/lib/app/access-policies.json），默认不配置。 配置后每次从 Redis 成功加载且内容变化时原子写入该文件；实例重启后若 Redis key 缺失， 从快照恢复最后一次成功加载的策略，避免 DENY 规则因 key 被淘汰或误删而在重启后失效。 |  | `chaos-gateway` |
| `chaos.gateway.access.policy-source` | `PolicySourceType` | `config` | 策略来源：CONFIG 只用本配置文件里的 policies；REDIS 额外从 Redis 读取动态策略。 | `config`, `redis` | `chaos-gateway` |
| `chaos.gateway.access.role-hierarchy` | `Map<String,List<String>>` |  | 角色继承关系，键继承值中的全部角色，例如 admin: [manager]。 |  | `chaos-gateway` |
| `chaos.gateway.access.rules` | `List<AccessRuleProperties>` |  | 路径与权限的映射规则，按顺序匹配，第一条命中的规则生效。 |  | `chaos-gateway` |
| `chaos.gateway.access.wildcard-permission-enabled` | `Boolean` | `true` | 是否允许 token 中的权限编码使用通配符，例如 order:* 覆盖 order:read。 |  | `chaos-gateway` |
| `chaos.gateway.blacklist` | `List<String>` |  | IP 黑名单。 |  | `chaos-gateway` |
| `chaos.gateway.cors.allow-credentials` | `Boolean` | `true` | 是否允许浏览器携带凭据；启用时 allowed-origins 必须使用精确来源。 |  | `chaos-gateway` |
| `chaos.gateway.cors.allowed-headers` | `List<String>` |  | 允许浏览器跨域发送的请求头。 |  | `chaos-gateway` |
| `chaos.gateway.cors.allowed-methods` | `List<String>` |  | 允许的跨域请求方法。 |  | `chaos-gateway` |
| `chaos.gateway.cors.allowed-origins` | `List<String>` |  | 允许跨域访问网关的精确来源；开启 CORS 时至少配置一个来源，不应使用通配符。 |  | `chaos-gateway` |
| `chaos.gateway.cors.enabled` | `Boolean` | `false` | 是否启用 Chaos 提供的 Gateway CORS 自动配置；默认关闭，避免升级后意外开放跨域访问。 |  | `chaos-gateway` |
| `chaos.gateway.cors.exposed-headers` | `List<String>` |  | 允许浏览器脚本读取的响应头。 |  | `chaos-gateway` |
| `chaos.gateway.cors.max-age` | `Duration` | `30m` | 浏览器缓存预检结果的时长。 |  | `chaos-gateway` |
| `chaos.gateway.cors.path-pattern` | `String` | `/**` | CORS 规则适用的路径模式。 |  | `chaos-gateway` |
| `chaos.gateway.fallback.enabled` | `Boolean` | `true` | 是否启用 Gateway 统一降级异常处理。 |  | `chaos-gateway` |
| `chaos.gateway.fallback.include-unhandled` | `Boolean` | `true` | 是否把未知异常也转换为统一 JSON。 |  | `chaos-gateway` |
| `chaos.gateway.gray-enabled` | `Boolean` | `true` | 是否启用灰度标签透传。 |  | `chaos-gateway` |
| `chaos.gateway.gray.allow-external-gray-tag` | `Boolean` | `false` | 是否允许信任外部客户端直接传入的 `X-Gray-Tag` 请求头；默认 `false`，防止外部伪造灰度头刺探金丝雀节点。 |  | `chaos-gateway` |
| `chaos.gateway.gray.rules` | `List<GrayRule>` |  | 灰度流量染色规则列表，按配置顺序匹配，首条命中规则生效。 |  | `chaos-gateway` |
| `chaos.gateway.internal-headers` | `List<String>` |  | 入站请求中需要无条件剔除的内部身份与治理请求头。 这些请求头只能由网关在认证与灰度打标后写入，客户端自带的值在入口处一律剥离（原始值仅暂存于交换属性）， 防止伪造用户身份、租户身份或灰度流量标签。 | `X-User-Id`, `X-Tenant-Id`, `X-Gray-Tag` | `chaos-gateway` |
| `chaos.gateway.nacos-routes.allowed-uri-hosts` | `List<String>` |  | 直连目标（http、https、ws、wss）允许的主机名，以 . 开头表示域名后缀。为空时不限制； 配置后可以挡住指向云元数据地址或任意内网主机的路由。lb:// 目标不受约束。 |  | `chaos-gateway` |
| `chaos.gateway.nacos-routes.allowed-uri-schemes` | `List<String>` |  | 路由目标允许的 URI 协议，默认 lb、http、https、ws、wss；其余协议（forward、file 等）的路由整批拒绝。 |  | `chaos-gateway` |
| `chaos.gateway.nacos-routes.clear-on-empty` | `Boolean` | `false` | Nacos 配置为空时是否清空当前动态路由。 |  | `chaos-gateway` |
| `chaos.gateway.nacos-routes.data-id` | `String` | `chaos-gateway-routes.yaml` | 路由配置 dataId。 |  | `chaos-gateway` |
| `chaos.gateway.nacos-routes.enabled` | `Boolean` | `false` | 是否启用 Nacos 动态路由。 |  | `chaos-gateway` |
| `chaos.gateway.nacos-routes.fail-fast` | `Boolean` | `false` | 初始加载失败时是否阻止应用启动。 |  | `chaos-gateway` |
| `chaos.gateway.nacos-routes.group` | `String` | `DEFAULT_GROUP` | 路由配置 group。 |  | `chaos-gateway` |
| `chaos.gateway.nacos-routes.timeout-ms` | `Long` | `3000` | 初始拉取配置超时时间，单位毫秒。 |  | `chaos-gateway` |
| `chaos.gateway.oauth2-clients` | `Map<String,OAuth2Client>` |  | 由 Gateway 代理 OAuth2 token 请求时使用的保密客户端注册。 注册名称由路由上的 `OAuth2ClientAuthentication` 过滤器引用。这里必须配置原始客户端密钥， 不能配置授权服务器保存的 BCrypt 摘要。 |  | `chaos-gateway` |
| `chaos.gateway.rate-limit.default-permits-per-second` | `Integer` | `100` | 默认每秒许可数。 |  | `chaos-gateway` |
| `chaos.gateway.rate-limit.enabled` | `Boolean` | `false` | 是否启用网关全局限流。 |  | `chaos-gateway` |
| `chaos.gateway.rate-limit.fail-open` | `Boolean` | `false` | 限流器（如 Redis）异常时是否放行。默认拒绝（返回 429）：放行意味着打挂限流存储就能关掉网关限流。 4.4.0 之前默认放行；更看重可用性时显式设为 true。 |  | `chaos-gateway` |
| `chaos.gateway.rate-limit.key-types` | `List<KeyType>` |  | 默认限流 key 维度。 | `route`, `path`, `ip`, `user`, `tenant` | `chaos-gateway` |
| `chaos.gateway.rate-limit.max-local-keys` | `Integer` | `10000` | 默认内存限流器最多保留的 key 数。 |  | `chaos-gateway` |
| `chaos.gateway.rate-limit.pre-auth-permits-per-second` | `Integer` | `0` | 鉴权前按客户端 IP 的每秒许可数，0 表示关闭（默认）。 全局限流排在鉴权之后，鉴权失败（401）的请求不计数；开启后在验签与 introspection 之前先按 IP 限流， 防止随机 token 洪水打到授权服务器。与 `enabled` 相互独立，同样跳过 `skip-paths`，不计 OPTIONS 预检。 网关位于负载均衡或 Ingress 之后时必须同时配置 `chaos.web.forwarding.trusted-proxies`： 否则客户端 IP 全部解析为代理地址，所有用户共用一个桶。 |  | `chaos-gateway` |
| `chaos.gateway.rate-limit.rules` | `List<Rule>` |  | 路径级限流规则。 |  | `chaos-gateway` |
| `chaos.gateway.rate-limit.skip-paths` | `List<String>` |  | 跳过限流的路径（Ant 风格）。 与鉴权白名单相互独立：登录、验证码等接口通常在鉴权白名单中，但恰恰最需要限流。 |  | `chaos-gateway` |
| `chaos.gateway.reject-ambiguous-path` | `Boolean` | `true` | 是否拒绝包含路径穿越或歧义编码（`..`、`%2e`、`%2f`、`;`、反斜杠等）的请求。 白名单按解码后的路径匹配，而下游容器会再做一次规范化；两者不一致时可能绕过鉴权，因此默认直接返回 400。 |  | `chaos-gateway` |
| `chaos.gateway.resilience.rules` | `Map<String,RouteResilienceRule>` |  | 按路由 ID（如 `example-order-service`）覆盖 `chaos.resilience.*` 默认策略，只需填写要覆盖的字段。 |  | `chaos-gateway` |
| `chaos.gateway.tenant.allow-authenticated-tenant-selection` | `Boolean` | `false` | 已认证但 token 中没有租户 claim 的请求（平台用户、client_credentials 等）是否允许通过租户请求头选择租户。 默认 `false`：这类请求携带租户请求头时返回 403，防止任意选择租户并透传给下游。 开启前请确认下游服务会校验调用方对目标租户的访问权限（例如平台管理员权限）。 |  | `chaos-gateway` |
| `chaos.gateway.tenant.enabled` | `Boolean` | `true` | 是否启用租户状态校验。 |  | `chaos-gateway` |
| `chaos.gateway.tenant.fail-closed` | `Boolean` | `true` | 租户 ID 缺失、未知或不可访问时是否拒绝请求。 |  | `chaos-gateway` |
| `chaos.gateway.tenant.header-name` | `String` | `X-Tenant-Id` | 租户 ID 请求头名称。 |  | `chaos-gateway` |
| `chaos.gateway.whitelist` | `List<String>` |  | 鉴权白名单路径。 |  | `chaos-gateway` |

## chaos.job

| 配置项 | 类型 | 默认值 | 说明 | 可选值 | 所属 artifact |
| --- | --- | --- | --- | --- | --- |
| `chaos.job.enabled` | `Boolean` | `true` | 是否启用定时任务自动装配。 |  | `chaos-autoconfigure` |
| `chaos.job.lock.key-prefix` | `String` | `chaos:job:` | 任务锁 key 前缀，最终 key 为 `key-prefix + jobName`（Redis 实现还会叠加 chaos.redis.key-prefix）。 |  | `chaos-autoconfigure` |
| `chaos.job.lock.lease-time` | `Duration` |  | 锁租约。为空时使用 Redisson watchdog 自动续期，任务执行多久锁就持有多久； 显式设置时必须大于任务最长执行时间，否则锁到期后其他实例可能并发执行。 |  | `chaos-autoconfigure` |
| `chaos.job.lock.min-hold-time` | `Duration` | `1s` | 最小持锁时间（类似 ShedLock 的 lockAtLeastFor）。任务结束早于该时长时，其他实例在剩余时间内的同名任务触发会被跳过， 避免实例间时钟偏差导致同一调度点被执行多次；应大于实例间最大时钟偏差、小于任务最短调度间隔，0 表示执行结束立即释放。 |  | `chaos-autoconfigure` |
| `chaos.job.scheduling-enabled` | `Boolean` | `true` | 是否开启 Spring `@EnableScheduling`。默认开启；应用自行管理调度（如 XXL-JOB）时可关闭。 |  | `chaos-autoconfigure` |

## chaos.logging

| 配置项 | 类型 | 默认值 | 说明 | 可选值 | 所属 artifact |
| --- | --- | --- | --- | --- | --- |
| `chaos.logging.max-file-size` | `DataSize` | `100MB` | 单个滚动日志文件的最大体积上限，超过后切分新分片，供 chaos-trace 内置 Logback/Log4j2 模板读取。 |  | `chaos-trace` |
| `chaos.logging.max-history` | `Integer` | `30` | 滚动日志文件保留的最大历史天数（或历史归档窗口数），供 chaos-trace 内置 Logback/Log4j2 模板读取。 |  | `chaos-trace` |
| `chaos.logging.total-size-cap` | `DataSize` | `10GB` | 每类滚动日志归档占用的磁盘总容量上限，超出后优先清理最旧归档，供 chaos-trace 内置 Logback 模板读取。 |  | `chaos-trace` |

## chaos.mq

| 配置项 | 类型 | 默认值 | 说明 | 可选值 | 所属 artifact |
| --- | --- | --- | --- | --- | --- |
| `chaos.mq.consumer.group` | `String` | `""` | 消费组，参与幂等键。为空时使用 `spring.application.name`；多个服务消费同一 topic 时必须不同。 |  | `chaos-autoconfigure` |
| `chaos.mq.consumer.idempotent-enabled` | `Boolean` | `true` | 是否按 consumerGroup + topic + messageId 做消费幂等。开启时容器中必须有 IdempotentRepository。 |  | `chaos-autoconfigure` |
| `chaos.mq.consumer.idempotent-ttl` | `Duration` | `1d` | 消费完成标记的保留时长，即幂等窗口。应大于 MQ 最长重投间隔。 |  | `chaos-autoconfigure` |
| `chaos.mq.consumer.inbox.cleanup-batch-size` | `Integer` | `500` | 每批清理条数。 |  | `chaos-autoconfigure` |
| `chaos.mq.consumer.inbox.cleanup-interval` | `Duration` | `1h` | 清理过期记录的间隔。 |  | `chaos-autoconfigure` |
| `chaos.mq.consumer.inbox.enabled` | `Boolean` | `false` | 是否用 Inbox 表做消费去重：去重记录与业务数据在同一数据库事务提交，替代 Redis 幂等标记。 作用于经 ReliableMessageConsumerFactory 包装的消费者（含自动织入的 RocketMQ 监听器）； 普通 @KafkaListener 方法需在方法内调用 InboxTemplate#executeOnce。 |  | `chaos-autoconfigure` |
| `chaos.mq.consumer.inbox.retention` | `Duration` | `30d` | 去重记录保留时长，应大于 MQ 最长重投间隔与人工重放死信的时间窗；超过后同一消息再次投递会重新执行。 |  | `chaos-autoconfigure` |
| `chaos.mq.consumer.inbox.table-name` | `String` | `chaos_mq_inbox` | inbox 表名，必须与业务表在同一数据源，只允许普通标识符（可带 schema 前缀）。 |  | `chaos-autoconfigure` |
| `chaos.mq.consumer.kafka-auto-wrap` | `Boolean` | `true` | 是否自动为 Spring Kafka 监听容器工厂织入上下文还原与消费幂等拦截器。 |  | `chaos-autoconfigure` |
| `chaos.mq.consumer.kafka-error-handler.backoff-interval` | `Duration` | `2s` | 重试固定退避间隔。 |  | `chaos-autoconfigure` |
| `chaos.mq.consumer.kafka-error-handler.dead-letter-enabled` | `Boolean` | `true` | 重试耗尽后是否转发至死信 Topic。 |  | `chaos-autoconfigure` |
| `chaos.mq.consumer.kafka-error-handler.dead-letter-suffix` | `String` | `.DLT` | 死信 Topic 后缀。 |  | `chaos-autoconfigure` |
| `chaos.mq.consumer.kafka-error-handler.enabled` | `Boolean` | `false` | 是否启用框架提供的 Kafka 消费重试与死信错误处理器。 |  | `chaos-autoconfigure` |
| `chaos.mq.consumer.kafka-error-handler.max-retries` | `Long` | `3` | 消费失败最大重试次数（不含首次执行）。 |  | `chaos-autoconfigure` |
| `chaos.mq.consumer.kafka-error-handler.replay-endpoint-enabled` | `Boolean` | `false` | 是否启用死信查询与重放端点 `chaosMqKafkaDlt`，默认关闭，只应在内部管理端口暴露。 |  | `chaos-autoconfigure` |
| `chaos.mq.consumer.processing-ttl` | `Duration` | `5m` | 处理中标记的保留时长，应大于单条消息最长处理耗时；进程崩溃后到期即可重新消费。 |  | `chaos-autoconfigure` |
| `chaos.mq.consumer.rocketmq-auto-wrap` | `Boolean` | `true` | 是否自动为 RocketMQ 监听容器织入上下文还原与消费幂等。 |  | `chaos-autoconfigure` |
| `chaos.mq.consumer.rocketmq-dead-letter.replay-endpoint-enabled` | `Boolean` | `false` | 是否启用死信查看与重放端点 `chaosMqRocketDlq`，默认关闭，只应在内部管理端口暴露。 |  | `chaos-autoconfigure` |
| `chaos.mq.consumer.rocketmq-dead-letter.replay-group` | `String` | `""` | 保存重放进度的消费组，不能与业务消费组相同；为空时使用 应用名-dlq-replay。 |  | `chaos-autoconfigure` |
| `chaos.mq.consumer.trust-context-headers` | `Boolean` | `true` | 是否允许把消息头中的租户、用户还原到消费线程的请求上下文（驱动 MyBatis 租户改写与数据权限）。 消息头可被任何能向 topic 投递消息的一方伪造，因此开启后也只还原受信消息：上下文签名有效 （chaos.mq.context-signature.secret），或 topic 列入 trusted-topics。trace 与灰度标签不受影响。 |  | `chaos-autoconfigure` |
| `chaos.mq.consumer.trusted-topics` | `List<String>` |  | 无签名消息允许还原租户、用户消息头的 topic 白名单，以 * 结尾的条目按前缀匹配（如 order.*），单独的 * 表示全部 topic。为空表示不信任任何 topic（4.4.0 起；此前为空表示全部受信），此时只有签名有效的消息才还原。 |  | `chaos-autoconfigure` |
| `chaos.mq.context-signature.previous-secrets` | `List<String>` |  | 仅用于验签的历史密钥，密钥轮换期间保留旧密钥，待在途消息消费完后移除。 |  | `chaos-autoconfigure` |
| `chaos.mq.context-signature.secret` | `String` |  | 签名密钥，至少 32 字节，收发同一消息的所有服务必须一致。配置后发布端自动签名、消费端自动验签； 为空时不签名也不验签，消费端只按 chaos.mq.consumer.trusted-topics 判定。应通过环境变量或密钥管理服务注入。 |  | `chaos-autoconfigure` |
| `chaos.mq.outbox.claim-strategy` | `ClaimStrategy` | `auto` | 抢占到期消息的方式：auto 在存在管理 outbox 数据源的事务管理器且数据库为 PostgreSQL 9.5+ 时使用 FOR UPDATE SKIP LOCKED，否则使用条件 UPDATE；skip-locked 强制使用（没有匹配的事务管理器时启动失败）； conditional-update 始终使用条件 UPDATE。MySQL/MariaDB 不会被 auto 选中：抢占查询同时匹配待发送与超时的 SENDING 消息并按 next_retry_at、created_at 排序，无法按索引顺序读取，InnoDB 会锁住所有匹配行（REPEATABLE READ 下含间隙锁）直到事务提交，阻塞其他实例、结果回写和业务插入；在 MySQL 上显式配置 skip-locked 前请评估锁范围。 |  | `chaos-autoconfigure` |
| `chaos.mq.outbox.claim-timeout` | `Duration` | `5m` | SENDING 状态超过该时间后允许其他实例重新抢占派发，应明显大于 send-timeout。 |  | `chaos-autoconfigure` |
| `chaos.mq.outbox.cleanup.batch-size` | `Integer` | `500` | 每批删除条数。 |  | `chaos-autoconfigure` |
| `chaos.mq.outbox.cleanup.enabled` | `Boolean` | `true` | 是否定期删除已发送消息，避免 outbox 表无限增长。 |  | `chaos-autoconfigure` |
| `chaos.mq.outbox.cleanup.interval` | `Duration` | `1h` | 清理间隔。 |  | `chaos-autoconfigure` |
| `chaos.mq.outbox.cleanup.retention` | `Duration` | `7d` | 已发送消息保留时长。 |  | `chaos-autoconfigure` |
| `chaos.mq.outbox.dispatcher.batch-size` | `Integer` | `100` | 每轮抢占的消息条数。 |  | `chaos-autoconfigure` |
| `chaos.mq.outbox.dispatcher.concurrency` | `Integer` | `1` | 批内并发发送数，1 表示逐条发送。带相同顺序键（消息头 chaos-ordering-key）的消息始终按序发送； 没有顺序键的消息并发后不再保证按写入顺序到达。大于 1 时自定义 MessagePublisher 与 DeadLetterMessageHandler 必须线程安全，且每个并发发送会占用一个数据库连接回写状态，应小于连接池大小。 |  | `chaos-autoconfigure` |
| `chaos.mq.outbox.dispatcher.enabled` | `Boolean` | `true` | 是否自动运行派发器。需要同时存在 outbox 仓储和真实 MessagePublisher（Kafka/RocketMQ/自定义）。 |  | `chaos-autoconfigure` |
| `chaos.mq.outbox.dispatcher.initial-delay` | `Duration` | `10s` | 应用启动后首次派发延迟。 |  | `chaos-autoconfigure` |
| `chaos.mq.outbox.dispatcher.interval` | `Duration` | `1s` | 两轮派发之间的间隔。 |  | `chaos-autoconfigure` |
| `chaos.mq.outbox.dispatcher.max-retry-times` | `Integer` | `10` | 最大重试次数，超过后进入死信。 |  | `chaos-autoconfigure` |
| `chaos.mq.outbox.dispatcher.retry-backoff` | `Duration` | `30s` | 固定重试间隔；`exponential` 策略下为首次重试间隔。 |  | `chaos-autoconfigure` |
| `chaos.mq.outbox.dispatcher.retry-max-backoff` | `Duration` | `30m` | `exponential` 策略的最大重试间隔，不能小于 `retry-backoff`。 |  | `chaos-autoconfigure` |
| `chaos.mq.outbox.dispatcher.retry-multiplier` | `Double` | `2` | `exponential` 策略每次失败后的间隔倍数。 |  | `chaos-autoconfigure` |
| `chaos.mq.outbox.dispatcher.retry-strategy` | `RetryStrategy` | `fixed` | 重试退避策略：`fixed` 固定间隔；`exponential` 从 `retry-backoff` 起按倍数递增并带随机抖动。 |  | `chaos-autoconfigure` |
| `chaos.mq.outbox.enabled` | `Boolean` | `true` | 是否启用 JDBC outbox 自动装配。 |  | `chaos-autoconfigure` |
| `chaos.mq.outbox.health.dead-letter-threshold` | `Long` | `100` | 死信条数告警阈值，超过则判定为不健康。 |  | `chaos-autoconfigure` |
| `chaos.mq.outbox.health.enabled` | `Boolean` | `true` | 是否注册 outbox 健康指示器。 |  | `chaos-autoconfigure` |
| `chaos.mq.outbox.health.pending-threshold` | `Long` | `10000` | 待派发条数告警阈值，超过则判定为不健康。 |  | `chaos-autoconfigure` |
| `chaos.mq.outbox.ops-endpoint.enabled` | `Boolean` | `false` | 是否启用 `chaosMqOutboxOps` Actuator 运维端点（默认关闭）。 |  | `chaos-autoconfigure` |
| `chaos.mq.outbox.ops-endpoint.min-retention` | `Duration` | `1h` | 运维端点清理死信时允许的最小保留期，请求的保留期小于该值时返回 400，避免一次调用删除全部死信。 |  | `chaos-autoconfigure` |
| `chaos.mq.outbox.strict-ordering` | `Boolean` | `true` | outbox 表存在 ordering_key 列时，是否按顺序键（消息头 chaos-ordering-key）严格顺序派发： 同键存在更早的未结束消息（PENDING/RETRYING/SENDING）时，后面的消息不会被派发；进入死信的消息不再阻塞。 表中没有该列时此开关无效果。 |  | `chaos-autoconfigure` |
| `chaos.mq.outbox.table-name` | `String` | `chaos_mq_outbox` | outbox 表名，只允许普通标识符（可带 schema 前缀）。 |  | `chaos-autoconfigure` |
| `chaos.mq.outbox.trusted-payload-packages` | `List<String>` |  | 允许按消息头 chaos-payload-type 把 outbox 载荷还原成对象的包前缀（含子包），如 com.acme.order。 为空表示不限制（兼容默认）；配置后其余类型的载荷原样透传 JSON，不实例化类。JDK 的集合、字符串、数字和时间类型始终允许。 |  | `chaos-autoconfigure` |
| `chaos.mq.publisher.send-timeout` | `Duration` | `10s` | 等待 broker 确认的超时时间。超时视为发送失败，由 outbox 重试。 |  | `chaos-autoconfigure` |

## chaos.mybatis

| 配置项 | 类型 | 默认值 | 说明 | 可选值 | 所属 artifact |
| --- | --- | --- | --- | --- | --- |
| `chaos.mybatis.data-scope.empty-condition-behavior` | `EmptyConditionBehavior` | `deny` | 空数据权限条件处理策略。 | `deny`, `ignore` | `chaos-mybatis` |
| `chaos.mybatis.data-scope.enabled` | `Boolean` | `true` | 是否启用数据权限扩展点。 |  | `chaos-mybatis` |
| `chaos.mybatis.data-scope.ignore-table-prefixes` | `List<String>` |  | 忽略数据权限改写的表名前缀。默认为空（4.4.0 之前默认 sys_），确实需要时请显式配置。 |  | `chaos-mybatis` |
| `chaos.mybatis.data-scope.ignore-tables` | `List<String>` |  | 忽略数据权限改写的精确表名。 |  | `chaos-mybatis` |
| `chaos.mybatis.data-scope.missing-scope-behavior` | `MissingScopeBehavior` | `warn` | 访问 required-tables 中的表却没有声明数据权限时的处理策略，默认只告警。 |  | `chaos-mybatis` |
| `chaos.mybatis.data-scope.numeric-columns` | `List<String>` |  | 在 PostgreSQL 同系方言下以数值字面量输出的列名白名单（忽略大小写）。 默认留空，保持单引号 SQL 字面量以同时兼容 `VARCHAR`（如 `created_by`）与 `BIGINT` 列。 |  | `chaos-mybatis` |
| `chaos.mybatis.data-scope.required-tables` | `List<String>` |  | 必须带数据权限的表（精确表名，忽略大小写）。数据权限是按方法声明的：访问这些表的 SQL 如果不在任何 `@DataScope` 范围内执行，按 missing-scope-behavior 处理，用来发现漏标。默认为空，不检查。 |  | `chaos-mybatis` |
| `chaos.mybatis.data-scope.standard-provider.all-scope-roles` | `Set<String>` |  | 默认拥有全量数据权限（`ALL`）的角色编码集合。 |  | `chaos-mybatis` |
| `chaos.mybatis.data-scope.standard-provider.data-scope-attribute` | `String` | `dataScope` | 从 `AccessSubject.attributes()` 动态读取主体数据权限级别的属性键名。 |  | `chaos-mybatis` |
| `chaos.mybatis.data-scope.standard-provider.default-scope-type` | `StandardScopeType` |  | 未匹配显式 scope 名、主体属性或角色映射时的兜底范围类型（默认 `null`，即交由 `empty-condition-behavior` 拒绝）。 |  | `chaos-mybatis` |
| `chaos.mybatis.data-scope.standard-provider.dept-column` | `String` | `dept_id` | `DEPT` / `DEPT_IN` 部门数据权限默认过滤列名。 |  | `chaos-mybatis` |
| `chaos.mybatis.data-scope.standard-provider.dept-id-attribute` | `String` | `deptId` | 从 `AccessSubject.attributes()` 读取当前部门 ID 的属性键名。 |  | `chaos-mybatis` |
| `chaos.mybatis.data-scope.standard-provider.dept-ids-attribute` | `String` | `deptIds` | 从 `AccessSubject.attributes()` 读取可见部门 ID 列表的属性键名。 |  | `chaos-mybatis` |
| `chaos.mybatis.data-scope.standard-provider.enabled` | `Boolean` | `false` | 是否启用内置 `StandardDataScopeProvider`（开启后替代默认 `NoopDataScopeProvider`）。 |  | `chaos-mybatis` |
| `chaos.mybatis.data-scope.standard-provider.role-scopes` | `Map<String,StandardScopeType>` |  | 角色编码到标准数据权限范围类型的映射（多角色命中时取最宽范围：`ALL > DEPT_IN > DEPT > SELF`）。 |  | `chaos-mybatis` |
| `chaos.mybatis.data-scope.standard-provider.scopes` | `Map<String,ScopeMapping>` |  | 业务自定义命名 scope（如 `order`、`customer`）到列名/别名及固定范围类型的映射。 |  | `chaos-mybatis` |
| `chaos.mybatis.data-scope.standard-provider.self-column` | `String` | `created_by` | `SELF` 本人数据权限默认过滤列名。 |  | `chaos-mybatis` |
| `chaos.mybatis.db-type` | `DbType` | `mysql` | 分页插件数据库类型。 | `mysql`, `mariadb`, `postgre-sql`, `oracle`, `sql-server`, `h2`, `dm`, `kingbase-es`, `ocean-base` | `chaos-mybatis` |
| `chaos.mybatis.encryption.blind-index-key` | `String` |  | 盲索引 HMAC 密钥，Base64 编码，至少 32 字节；只用于加密字段的等值查询，一旦使用不能更换。 |  | `chaos-mybatis` |
| `chaos.mybatis.encryption.enabled` | `Boolean` | `false` | 是否开启字段加密。开启后实体字段可使用 EncryptedStringTypeHandler。 |  | `chaos-mybatis` |
| `chaos.mybatis.encryption.keys` | `Map<String,String>` |  | 数据密钥，keyId → Base64 编码的 32 字节 AES 密钥（openssl rand -base64 32）。通过环境变量注入，不要写进仓库。 |  | `chaos-mybatis` |
| `chaos.mybatis.encryption.plaintext-fallback` | `Boolean` | `false` | 解密时遇到非密文格式的值是否原样返回。只在把存量明文数据迁移为密文期间开启，迁移完成后关闭。 |  | `chaos-mybatis` |
| `chaos.mybatis.encryption.primary-key-id` | `String` |  | 加密新数据使用的密钥 ID，必须是 keys 中的一项。 |  | `chaos-mybatis` |
| `chaos.mybatis.id-generator.datacenter-id` | `Long` |  | 数据中心 ID，取值范围 0-31；生产多节点建议显式指定且保持唯一组合。 |  | `chaos-mybatis` |
| `chaos.mybatis.id-generator.lease-time` | `Duration` | `30s` | Redis 节点租约时长，至少 3 秒，默认 30 秒；续期周期为租约的三分之一。 |  | `chaos-mybatis` |
| `chaos.mybatis.id-generator.max-node-id` | `Integer` | `1023` | 允许配置的 `node-id` 最大上限（默认 1023）；需要为停机恢复等运维工具保留高位节点时可设为 1022。 |  | `chaos-mybatis` |
| `chaos.mybatis.id-generator.namespace` | `String` |  | Redis 节点租约命名空间：同一命名空间内的实例共享 1024 个节点槽位。 |  | `chaos-mybatis` |
| `chaos.mybatis.id-generator.node-allocation` | `NodeAllocation` | `auto` | 节点分配方式。 |  | `chaos-mybatis` |
| `chaos.mybatis.id-generator.node-id` | `Integer` |  | 统一 10 位雪花节点编号（0-1023），等价于 `workerId = nodeId & 31` 与 `datacenterId = nodeId >> 5`； 与 `worker-id`/`datacenter-id` 互斥，不能同时配置。 |  | `chaos-mybatis` |
| `chaos.mybatis.id-generator.required-prod-env-property` | `String` | `""` | 生产环境（激活 `prod`/`production`/`prd` profile 或开启生产安全模式）强制要求显式存在的 环境属性或环境变量名（例如 `GONGCELIAN_SNOWFLAKE_NODE_ID`）；留空时不额外校验特定环境变量名。 |  | `chaos-mybatis` |
| `chaos.mybatis.id-generator.worker-id` | `Long` |  | 工作机器 ID，取值范围 0-31；生产多节点建议显式指定且保持唯一组合。 |  | `chaos-mybatis` |
| `chaos.mybatis.pagination.max-limit` | `Long` | `500` | 单页最大条数。 |  | `chaos-mybatis` |
| `chaos.mybatis.pagination.overflow` | `Boolean` | `false` | 页码超过总页数时是否回到第一页。 |  | `chaos-mybatis` |
| `chaos.mybatis.preserve-insert-time` | `Boolean` | `false` | 新增时是否保留实体上已有的 createdAt / updatedAt。默认覆盖为当前时间，防止客户端经 DTO 拷贝伪造创建时间； 数据迁移、历史数据导入需要保留原始时间时设为 true。 |  | `chaos-mybatis` |
| `chaos.mybatis.read-write.enabled` | `Boolean` | `false` | 是否开启读写分离。 |  | `chaos-mybatis` |
| `chaos.mybatis.read-write.fallback-to-primary` | `Boolean` | `true` | 所有副本都不可用（获取连接失败或处于退避期）时，只读事务是否改用主库连接；关闭后直接抛出获取连接的异常。 |  | `chaos-mybatis` |
| `chaos.mybatis.read-write.replicas` | `List<Replica>` |  | 只读副本列表，多个时轮询；未单独配置的连接池参数沿用 HikariCP 默认值。 |  | `chaos-mybatis` |
| `chaos.mybatis.read-write.unhealthy-backoff` | `Duration` | `30s` | 副本获取连接失败后被跳过的时长，期满后由下一次只读请求顺带重新探测。 |  | `chaos-mybatis` |
| `chaos.mybatis.slow-sql.enabled` | `Boolean` | `true` | 是否启用慢 SQL 拦截监控与指标统计。 |  | `chaos-mybatis` |
| `chaos.mybatis.slow-sql.threshold` | `Duration` | `500ms` | 慢 SQL 判定耗时阈值，默认 500 毫秒。 |  | `chaos-mybatis` |
| `chaos.mybatis.tenant.column` | `String` | `tenant_id` | 租户字段名。 |  | `chaos-mybatis` |
| `chaos.mybatis.tenant.column-guard-enabled` | `Boolean` | `true` | 是否校验写入的租户列取值：INSERT 写入或 UPDATE `SET` 的租户列不等于当前租户时拒绝（`FORBIDDEN`）。 需要跨租户写入的语句优先在 Mapper 方法上标注 `@InterceptorIgnore(tenantLine = "true")`， 只有整体不需要校验时才关闭。 |  | `chaos-mybatis` |
| `chaos.mybatis.tenant.datasource-idle-timeout` | `Duration` | `0` | 动态租户数据源（由 TenantDataSourceProvider 按需创建）的空闲淘汰时长：超过该时长没有被取用的连接池会被关闭， 租户再次访问时重新创建。默认 0 表示不淘汰；启用时应大于最长事务耗时，建议不小于 30 分钟。 |  | `chaos-mybatis` |
| `chaos.mybatis.tenant.default-schema` | `String` | `""` | 独立 Schema 模式下连接归还连接池时恢复的默认 Schema（为空时自动读取连接初始 Schema）。 |  | `chaos-mybatis` |
| `chaos.mybatis.tenant.enabled` | `Boolean` | `true` | 是否启用多租户 SQL 改写。 |  | `chaos-mybatis` |
| `chaos.mybatis.tenant.id-pattern` | `String` | `[A-Za-z0-9_.:@-]{1,128}` | 租户 ID 白名单正则。租户 ID 会拼入 SQL 字面量，不匹配时拒绝执行 SQL。 默认值与 chaos-core RequestContextSnapshot 的校验规则保持一致。 |  | `chaos-mybatis` |
| `chaos.mybatis.tenant.ignore-table-prefixes` | `List<String>` |  | 忽略多租户改写的表名前缀。默认为空：命中的表不追加租户条件也不受写入防护， 4.4.0 之前默认的 sys_ 会让 sys_user 这类表跨租户可见，确实需要时请显式配置。 |  | `chaos-mybatis` |
| `chaos.mybatis.tenant.ignore-tables` | `List<String>` |  | 忽略多租户改写的精确表名。 |  | `chaos-mybatis` |
| `chaos.mybatis.tenant.missing-tenant-behavior` | `MissingTenantBehavior` | `deny` | 当前租户 ID 缺失时的处理策略。 | `deny`, `ignore` | `chaos-mybatis` |
| `chaos.mybatis.tenant.routing-enabled` | `Boolean` | `false` | 是否自动将主数据源包装为支持 `DATABASE` / `SCHEMA` 多租户物理隔离切换的动态路由数据源。 |  | `chaos-mybatis` |
| `chaos.mybatis.tenant.schema-prefix` | `String` | `""` | 独立 Schema 模式下自动叠加在租户 ID 前的 Schema 前缀（如 `"tenant_"`）。 |  | `chaos-mybatis` |

## chaos.nacos

| 配置项 | 类型 | 默认值 | 说明 | 可选值 | 所属 artifact |
| --- | --- | --- | --- | --- | --- |
| `chaos.nacos.data-id-prefix` | `String` | `chaos` | 配置中心 dataId 前缀。 |  | `chaos-autoconfigure` |
| `chaos.nacos.group` | `String` | `DEFAULT_GROUP` | 配置中心 group。 |  | `chaos-autoconfigure` |
| `chaos.nacos.metadata-prefix` | `String` | `chaos` | 服务实例元数据键名前缀。 |  | `chaos-autoconfigure` |

## chaos.number

| 配置项 | 类型 | 默认值 | 说明 | 可选值 | 所属 artifact |
| --- | --- | --- | --- | --- | --- |
| `chaos.number.jdbc.cleanup-batch-size` | `Integer` | `1000` | 每次清理最多删除的记录数。 |  | `chaos-autoconfigure` |
| `chaos.number.jdbc.cleanup-interval` | `Duration` | `1d` | 清理间隔，仅在配置 retention 后生效。 |  | `chaos-autoconfigure` |
| `chaos.number.jdbc.retention` | `Duration` |  | 历史周期计数记录的保留时长，配置后定时清理已结束周期（按日、按月、按年重置）的记录；不配置则不清理。 至少 2 天，避免时钟偏差或跨时区实例仍在使用的周期被删除后重新从 1 计数。永不重置的规则不受影响。 |  | `chaos-autoconfigure` |
| `chaos.number.jdbc.step` | `Integer` | `100` | 每次分配的号段大小；越大访问数据库越少，重启后跳号越多。1 表示严格连续。 |  | `chaos-autoconfigure` |
| `chaos.number.jdbc.table-name` | `String` | `chaos_sequence` | 表名。 |  | `chaos-autoconfigure` |
| `chaos.number.rules` | `Map<String,Rule>` |  | 单号规则：规则编码 → 规则。 |  | `chaos-autoconfigure` |
| `chaos.number.store` | `Store` | `memory` | 计数器存储：memory（仅开发，重启后重复）、redis（INCR，需开启 AOF）或 jdbc（数据库号段）。 |  | `chaos-autoconfigure` |
| `chaos.number.zone` | `String` |  | 计算日期与重置周期的时区，所有实例必须一致；为空时使用系统时区。 |  | `chaos-autoconfigure` |

## chaos.openapi

| 配置项 | 类型 | 默认值 | 说明 | 可选值 | 所属 artifact |
| --- | --- | --- | --- | --- | --- |
| `chaos.openapi.oauth2.client-id` | `String` | `gateway-injected` | Swagger UI 预填的客户端标识。该值会发送到浏览器，只能配置公开占位值，真实客户端凭据应由网关注入。 |  | `chaos-autoconfigure` |
| `chaos.openapi.oauth2.client-secret` | `String` | `gateway-injected` | Swagger UI 预填的客户端密钥占位值。该值会发送到浏览器，不得配置真实客户端密钥。 |  | `chaos-autoconfigure` |
| `chaos.openapi.oauth2.enabled` | `Boolean` | `false` | 是否把 OAuth2 密码登录方案写入 OpenAPI 文档；默认关闭，建议仅在开发和测试环境开启。 |  | `chaos-autoconfigure` |
| `chaos.openapi.oauth2.global-security-requirement` | `Boolean` | `true` | 是否把每个登录方案作为全局安全要求写入 OpenAPI；多个方案之间采用 OR 关系。 |  | `chaos-autoconfigure` |
| `chaos.openapi.oauth2.schemes` | `Map<String,Scheme>` |  | 安全方案映射，key 是 OpenAPI security scheme 名称；至少配置一个登录方案。 |  | `chaos-autoconfigure` |
| `chaos.openapi.oauth2.scopes` | `Map<String,String>` |  | OAuth2 scope 与展示说明；配置的全部 scope 同时作为全局安全要求。 |  | `chaos-autoconfigure` |
| `chaos.openapi.oauth2.token-url-base` | `String` | `""` | 相对 token URL 的统一基地址；为空时保留相对地址，配置后可确保从业务服务端口打开 Swagger UI 仍通过网关登录。 |  | `chaos-autoconfigure` |

## chaos.process

| 配置项 | 类型 | 默认值 | 说明 | 可选值 | 所属 artifact |
| --- | --- | --- | --- | --- | --- |
| `chaos.process.engine` | `EngineType` | `memory` | 流程存储：memory（默认，仅开发和测试）、jdbc（生产）或 none（不注册引擎，由应用提供 ProcessEngine）。 | `memory`, `none`, `jdbc`, `redis` | `chaos-autoconfigure` |
| `chaos.process.ops-endpoint.enabled` | `Boolean` | `false` | 是否启用 `chaosProcessOps` Actuator 运维端点（默认关闭）。 |  | `chaos-autoconfigure` |
| `chaos.process.ops-endpoint.min-retention` | `Duration` | `1d` | 运维端点清理终态 Saga 与流程历史时允许的最小保留期，请求的保留期小于该值时返回 400，避免一次调用删除全部记录。 |  | `chaos-autoconfigure` |
| `chaos.process.overdue.batch-size` | `Integer` | `200` | 每轮最多处理的任务数。 |  | `chaos-autoconfigure` |
| `chaos.process.overdue.enabled` | `Boolean` | `true` | 是否运行超时扫描。 |  | `chaos-autoconfigure` |
| `chaos.process.overdue.interval` | `Duration` | `1m` | 扫描间隔，决定超时事件最晚延迟多久发出。 |  | `chaos-autoconfigure` |
| `chaos.process.retention.batch-size` | `Integer` | `500` | 单批删除的流程实例数与 Saga 记录数（分别计算）；每轮按批循环，直到清完或用完时间预算（间隔的一半，最多 5 分钟）。 |  | `chaos-autoconfigure` |
| `chaos.process.retention.enabled` | `Boolean` | `false` | 是否开启定期清理；默认关闭，历史数据只能通过运维端点手工归档。 |  | `chaos-autoconfigure` |
| `chaos.process.retention.interval` | `Duration` | `1h` | 两轮清理之间的间隔。 |  | `chaos-autoconfigure` |
| `chaos.process.retention.keep` | `Duration` | `180d` | 保留期：结束（Saga 为最后更新）早于该时长的记录会被删除。 |  | `chaos-autoconfigure` |
| `chaos.process.saga.batch-size` | `Integer` | `50` | 每轮恢复最多处理的实例数。 |  | `chaos-autoconfigure` |
| `chaos.process.saga.max-attempts` | `Integer` | `5` | 补偿失败后恢复任务的最大重试次数，超过后需要人工处理。 |  | `chaos-autoconfigure` |
| `chaos.process.saga.recovery-enabled` | `Boolean` | `true` | 是否运行定时恢复任务；关闭后可自行调用 SagaCoordinator#recover。 |  | `chaos-autoconfigure` |
| `chaos.process.saga.recovery-initial-delay` | `Duration` | `30s` | 启动后首次恢复的延迟。 |  | `chaos-autoconfigure` |
| `chaos.process.saga.recovery-interval` | `Duration` | `30s` | 两轮恢复的间隔。 |  | `chaos-autoconfigure` |
| `chaos.process.saga.stale-after` | `Duration` | `5m` | 实例多久未更新视为执行进程已崩溃并由恢复任务接管。必须大于单步最长耗时，否则仍在执行的实例会被误接管。 |  | `chaos-autoconfigure` |
| `chaos.process.saga.store` | `SagaStore` | `none` | Saga 状态存储。none 不持久化，进程在两步之间崩溃时不会补偿；jdbc 使用 chaos_saga_instance 表并启用崩溃恢复。 |  | `chaos-autoconfigure` |
| `chaos.process.saga.table-name` | `String` | `chaos_saga_instance` | JDBC 存储的表名。 |  | `chaos-autoconfigure` |
| `chaos.process.strict-variable-writes` | `Boolean` | `false` | 严格限制办理人写入的流程变量：为 `true` 时，没有声明 `ProcessNode#withWritableVariables` 的用户任务 节点不允许在办理时写入任何流程变量。默认 `false`（未声明时不限制，兼容旧定义）。 |  | `chaos-autoconfigure` |
| `chaos.process.table-prefix` | `String` | `chaos_process_` | JDBC 存储的表名前缀。 |  | `chaos-autoconfigure` |

## chaos.production-safety

| 配置项 | 类型 | 默认值 | 说明 | 可选值 | 所属 artifact |
| --- | --- | --- | --- | --- | --- |
| `chaos.production-safety.allow-unsafe-defaults` | `Boolean` | `false` | 是否放行全部 InMemory / Noop 等不安全默认实现（跳过检查，含授权服务器专属检查）；只放行个别实现时改用 chaos.production-safety.allowed-unsafe-defaults。 |  | `chaos-autoconfigure` |
| `chaos.production-safety.allowed-unsafe-defaults` | `List<String>` |  | 生产模式下按名称逐项放行的不安全实现。名称为实现类简单类名的 kebab-case（如 in-memory-rate-limiter、noop-jwt-revocation-service，违规提示中会给出），授权服务器另有 generated-jwk、plaintext-redis-jwk、localhost-issuer、memory-authorization-store、memory-client-store、memory-session-registry、noop-audit-publisher、noop-client-secret、noop-kickout-service；定时任务没有分布式锁时为 local-job-runner；危险开关的放行名称为 mybatis-missing-tenant-ignore、mybatis-empty-data-scope-ignore、mybatis-tenant-disabled、tenant-fail-open、jwt-revocation-fail-open、redis-tenant-isolation-disabled、jwt-issuer-audience-unrestricted、ai-mcp-any-client。 | `in-memory-rate-limiter`, `in-memory-idempotent-repository`, `noop-jwt-revocation-service`, `in-memory-nonce-store`, `generated-jwk`, `localhost-issuer`, `plaintext-redis-jwk`, `mybatis-missing-tenant-ignore`, `mybatis-empty-data-scope-ignore`, `mybatis-tenant-disabled`, `tenant-fail-open`, `jwt-revocation-fail-open`, `redis-tenant-isolation-disabled`, `jwt-issuer-audience-unrestricted`, `ai-mcp-any-client`, `memory-authorization-store`, `memory-client-store`, `memory-session-registry`, `noop-audit-publisher`, `noop-client-secret`, `noop-kickout-service`, `mybatis-encryption-plaintext-fallback`, `mybatis-encryption-shared-blind-index-key`, `local-job-runner` | `chaos-autoconfigure` |
| `chaos.production-safety.enabled` | `Boolean` | `true` | 是否启用生产安全检查。 |  | `chaos-autoconfigure` |
| `chaos.production-safety.fail-fast` | `Boolean` | `true` | 发现危险默认实现时是否阻断启动；false 时只输出告警，仅建议在灰度迁移期间使用。 |  | `chaos-autoconfigure` |
| `chaos.production-safety.non-production-profiles` | `List<String>` | `dev, development, local, test, testing, ci, it, integration-test, default` | 视为开发、测试环境的 profile 列表。激活了 profile 但既不在 chaos.production-safety.profiles 也不在本列表（如 online、release、live、staging）时按生产对待。 |  | `chaos-autoconfigure` |
| `chaos.production-safety.production-mode` | `Boolean` |  | 显式声明是否为生产模式；不设置时按 chaos.production-safety.profiles 与激活的 profile 判断。 |  | `chaos-autoconfigure` |
| `chaos.production-safety.profiles` | `List<String>` | `prod, production, prd` | 视为生产环境的 profile 列表。 | `prod`, `production`, `prd` | `chaos-autoconfigure` |
| `chaos.production-safety.require-explicit-environment` | `Boolean` | `false` | 没有激活任何 profile、也没有设置 production-mode 时是否按生产对待。默认 false：按非生产运行并在启动时输出显著告警。 |  | `chaos-autoconfigure` |

## chaos.redis

| 配置项 | 类型 | 默认值 | 说明 | 可选值 | 所属 artifact |
| --- | --- | --- | --- | --- | --- |
| `chaos.redis.global-cache-names` | `Set<String>` |  | 跨租户全局共享的缓存命名空间白名单（例如公共字典、行政区划等不区分租户的缓存名）。 |  | `chaos-autoconfigure` |
| `chaos.redis.json.key-prefix-enabled` | `Boolean` | `false` | 是否给 RedisJsonOperations 默认 Bean 的 key 加上 chaos.redis.key-prefix。 |  | `chaos-autoconfigure` |
| `chaos.redis.json.tenant-scoped` | `Boolean` | `false` | 是否让 RedisJsonOperations 默认 Bean 的 key 带租户段（t:<租户 ID>:，没有租户上下文时为 global:）。 |  | `chaos-autoconfigure` |
| `chaos.redis.key-prefix` | `String` | `""` | 幂等、分布式锁、限流、缓存 key、布隆过滤器和延迟队列的统一 key 前缀。 多个服务共用同一个 Redis 时强烈建议设置为应用名（例如 `${spring.application.name`}）， 否则同名 key 会互相冲突。默认空字符串；修改前缀后旧 key 不再生效， 请在发布窗口内评估锁互斥和延迟队列存量数据。JWT 黑名单需要跨服务共享，不受该前缀影响。 |  | `chaos-autoconfigure` |
| `chaos.redis.serializer.allowed-packages` | `Set<String>` |  | 业务方额外允许 `SafeJacksonRedisSerializer` 多态反序列化的包前缀或全限定类名白名单 （默认已放行 JDK 安全值类型与 `com.chaos.`，业务自定义包如 `com.acme.mall.` 应在此配置）。 |  | `chaos-autoconfigure` |
| `chaos.redis.tenant-isolation-enabled` | `Boolean` | `true` | 是否开启缓存 key 的多租户作用域隔离（默认开启）。对 CacheKeyStrategy、两级缓存和未开两级缓存时的 Spring Cache RedisCacheManager 都生效；生产模式下关闭需要具名放行 redis-tenant-isolation-disabled。 |  | `chaos-autoconfigure` |
| `chaos.redis.two-level-cache.broadcast-invalidation` | `Boolean` | `true` | 是否通过 Redis Pub/Sub 向同应用其他实例广播 L1 本地缓存失效通知。 |  | `chaos-autoconfigure` |
| `chaos.redis.two-level-cache.cache-null-values` | `Boolean` | `true` | 是否缓存 `null` 查询结果以防止缓存穿透。 |  | `chaos-autoconfigure` |
| `chaos.redis.two-level-cache.enabled` | `Boolean` | `false` | 是否启用 Caffeine（L1）+ Redis（L2）两级缓存。默认关闭，需显式开启。 |  | `chaos-autoconfigure` |
| `chaos.redis.two-level-cache.invalidation-topic` | `String` | `chaos:cache:invalidation` | 两级缓存跨实例 L1 失效广播使用的 Redis Pub/Sub 通道名（配置 `chaos.redis.key-prefix` 时自动叠加前缀）。 |  | `chaos-autoconfigure` |
| `chaos.redis.two-level-cache.l1-max-size` | `Long` | `10000` | 每个缓存命名空间在本地 L1（Caffeine）中保留的最大条目数。 |  | `chaos-autoconfigure` |
| `chaos.redis.two-level-cache.l1-ttl` | `Duration` | `5m` | 本地 L1（Caffeine）条目的写入过期时间。 |  | `chaos-autoconfigure` |
| `chaos.redis.two-level-cache.l2-ttl` | `Duration` | `30m` | 共享 L2（Redis）条目的默认过期时间。 |  | `chaos-autoconfigure` |
| `chaos.redis.two-level-cache.l2-ttl-jitter-factor` | `Double` | `0.1` | L2 过期时间随机抖动比例（范围 `0.0` 至 `0.5`，默认 `0.10` 即 ±10%），防止大批量 key 同秒集中过期引发缓存雪崩。 |  | `chaos-autoconfigure` |
| `chaos.redis.two-level-cache.null-value-ttl` | `Duration` | `30s` | 缓存空值占位符的独立短过期时间（默认 30 秒），避免使用长 `l2-ttl` 导致新增数据长时间不可见。 |  | `chaos-autoconfigure` |
| `chaos.redis.two-level-cache.single-flight` | `Boolean` | `true` | 是否开启按 key 分段单飞加载以防止热点缓存击穿。 |  | `chaos-autoconfigure` |

## chaos.resilience

| 配置项 | 类型 | 默认值 | 说明 | 可选值 | 所属 artifact |
| --- | --- | --- | --- | --- | --- |
| `chaos.resilience.call-timeout` | `Duration` |  | 单次下游调用额外超时预算；留空表示沿用底层 HTTP 客户端超时设置。 |  | `chaos-autoconfigure` |
| `chaos.resilience.enabled` | `Boolean` | `true` | 是否为出站调用（OpenFeign、`ServiceHttpClients`、WebFlux `WebClient`）与网关路由启用熔断及舱壁保护，默认开启。 |  | `chaos-autoconfigure` |
| `chaos.resilience.failure-rate-threshold-pct` | `Integer` | `50` | 触发断路器打开的失败率百分比阈值（1..100）。 |  | `chaos-autoconfigure` |
| `chaos.resilience.max-concurrent-calls` | `Integer` | `0` | 单目标服务并发舱壁上限；0 表示不限制并发。 |  | `chaos-autoconfigure` |
| `chaos.resilience.minimum-number-of-calls` | `Integer` | `10` | 计算失败率前至少需要的调用样本数。 |  | `chaos-autoconfigure` |
| `chaos.resilience.permitted-number-of-calls-in-half-open-state` | `Integer` | `5` | 半开探测期允许放行的请求次数。 |  | `chaos-autoconfigure` |
| `chaos.resilience.services` | `Map<String,ServiceResilienceRule>` |  | 按目标服务名（Feign 客户端名或 `host[:port]`）覆盖弹性策略。 |  | `chaos-autoconfigure` |
| `chaos.resilience.sliding-window-size` | `Integer` | `20` | 滑动统计窗口大小（按最近请求次数统计）。 |  | `chaos-autoconfigure` |
| `chaos.resilience.wait-duration-in-open-state` | `Duration` | `15s` | 断路器处于 OPEN 状态后的冷却等待时间。 |  | `chaos-autoconfigure` |

## chaos.security

| 配置项 | 类型 | 默认值 | 说明 | 可选值 | 所属 artifact |
| --- | --- | --- | --- | --- | --- |
| `chaos.security.access.admin-roles` | `List<String>` |  | 具备这些角色时 RBAC 直接放行（超级管理员）。默认 platform:super-admin；4.4.0 之前默认 admin， 容易和业务自建角色撞名，仍要使用时请显式配置。 |  | `chaos-security` |
| `chaos.security.access.admin-tenant-ids` | `List<String>` |  | 超级管理员角色只对这些租户的用户生效（通常是平台租户）。为空时取 chaos.tenant.platform-tenant-id； 两者都没配置则不限制租户。 |  | `chaos-security` |
| `chaos.security.access.combining-algorithm` | `PolicyCombiningAlgorithm` | `deny-overrides` | policies 之间的合并算法；配置策略与 RBAC 之间恒为拒绝优先，DENY 策略始终可以否决 RBAC 放行。 | `deny-overrides`, `allow-overrides`, `first-applicable` | `chaos-security` |
| `chaos.security.access.policies` | `List<AccessPolicyProperties>` |  | ABAC 授权策略。 |  | `chaos-security` |
| `chaos.security.access.policy-cache-ttl` | `Duration` | `30s` | 远端策略的本地缓存时长，也是策略改动生效的最大延迟；拉取失败时继续使用上一份快照。 |  | `chaos-security` |
| `chaos.security.access.policy-redis-key` | `String` | `chaos:security:access:policies` | 远端策略在 Redis 中的 key，值是与 policies 结构一致的 JSON 数组。 |  | `chaos-security` |
| `chaos.security.access.policy-snapshot-path` | `String` |  | 远端策略的本地快照文件路径（如 /var/lib/app/access-policies.json），默认不配置。 配置后每次从 Redis 成功加载且内容变化时原子写入该文件；实例重启后若 Redis key 缺失， 从快照恢复最后一次成功加载的策略，避免 DENY 规则因 key 被淘汰或误删而在重启后失效。 |  | `chaos-security` |
| `chaos.security.access.policy-source` | `PolicySourceType` | `config` | 策略来源：config 只用本配置文件里的 policies；redis 额外从 Redis 读取策略，改完无需重启。 |  | `chaos-security` |
| `chaos.security.access.role-hierarchy` | `Map<String,List<String>>` |  | 角色继承关系，键继承值中的全部角色，例如 admin: [manager]。 |  | `chaos-security` |
| `chaos.security.access.wildcard-permission-enabled` | `Boolean` | `true` | 是否允许主体权限编码使用通配符，例如 order:* 覆盖 order:read。 |  | `chaos-security` |
| `chaos.security.api-signature.clients` | `List<Client>` |  | 基于配置的调用方列表（app-key、secret、tenant-id、permissions、enabled）；调用方较多时注册自己的 ApiCredentialProvider Bean 代替。 |  | `chaos-security` |
| `chaos.security.api-signature.credential-redis-key-prefix` | `String` | `chaos:security:api-signature:credential:` | credential-source=redis 时开放 API 凭据在 Redis 中的键前缀。 |  | `chaos-security` |
| `chaos.security.api-signature.credential-source` | `String` | `config` | 开放 API 调用方凭据来源：config（默认，读取 clients 配置）或 redis（由 RedisApiCredentialProvider 从 Redis 动态读取）。 |  | `chaos-security` |
| `chaos.security.api-signature.enabled` | `Boolean` | `false` | 是否启用开放 API 签名校验。 |  | `chaos-security` |
| `chaos.security.api-signature.max-body-bytes` | `Long` | `1048576` | 参与签名的请求体最大字节数，超过时直接拒绝。 |  | `chaos-security` |
| `chaos.security.api-signature.paths` | `List<String>` | `/open/**` | 需要签名的路径（Spring PathPattern），命中的请求以签名代替 Bearer token 认证。 |  | `chaos-security` |
| `chaos.security.api-signature.window` | `Duration` | `5m` | 允许的时间偏差（前后各算）；nonce 保留两倍窗口。 |  | `chaos-security` |
| `chaos.security.enabled` | `Boolean` | `true` | 是否启用资源服务器鉴权；Servlet 资源服务、WebFlux 资源服务与网关共用，网关上关闭表示由下游服务自行验签。 |  | `chaos-autoconfigure` |
| `chaos.security.http-basic-enabled` | `Boolean` | `false` | 是否启用 HTTP Basic。 |  | `chaos-security` |
| `chaos.security.permit-all` | `List<String>` | `/actuator/health/**` | 允许匿名访问的路径（Ant 风格），Servlet 与 WebFlux 资源服务共用。 | `/actuator/health`, `/actuator/health/**`, `/v3/api-docs/**`, `/swagger-ui/**` | `chaos-autoconfigure` |
| `chaos.security.service-delegation.callers` | `Map<String,CallerRule>` |  | 允许发起服务委托的 OAuth2 `clientId` 到调用方规则映射。 |  | `chaos-security` |
| `chaos.security.service-delegation.enabled` | `Boolean` | `false` | 是否启用自动装配的 `ServiceDelegationFilter`。 |  | `chaos-security` |
| `chaos.security.service-delegation.max-body-bytes` | `Long` |  | 委托请求允许的最大请求体字节数，非正数表示不限制。 |  | `chaos-security` |
| `chaos.security.service-delegation.operator-header` | `String` |  | 受信服务调用方传递操作人的请求头名称。 |  | `chaos-security` |
| `chaos.security.service-delegation.paths` | `List<String>` | `/internal/**` | 需要执行服务委托身份校验的路径模式（Spring PathPattern），默认仅作用于 `/internal/**`； 配置为空列表时作用于全部路径（所有请求都必须是服务委托请求）。 |  | `chaos-security` |
| `chaos.security.service-delegation.require-operator` | `Boolean` | `true` | 是否要求必须携带非空的操作人请求头；设为 `false` 允许纯租户级后台服务委托调用。 |  | `chaos-security` |
| `chaos.security.service-delegation.required-scope` | `String` | `internal.delegate` | 服务凭证令牌必须包含的 OAuth2 scope。 |  | `chaos-security` |
| `chaos.security.service-delegation.tenant-header` | `String` |  | 受信服务调用方传递目标租户的请求头名称。 |  | `chaos-security` |
| `chaos.security.token.jwt.clock-skew` | `Duration` | `60s` | exp/nbf 校验允许的时钟偏差，作用于网关与 WebFlux 资源服务自建的 JWT 解码器； Servlet 资源服务使用 Spring Boot 创建的解码器（Spring Security 默认 60 秒）。 |  | `chaos-autoconfigure` |
| `chaos.security.token.jwt.revocation-check-enabled` | `Boolean` | `true` | 是否检查 JWT 撤销黑名单（需接入 `JwtRevocationService`，如 `chaos-redis-starter`）； opaque token 同样按该开关检查黑名单。 |  | `chaos-autoconfigure` |
| `chaos.security.token.jwt.revocation-fail-open` | `Boolean` | `false` | 撤销服务（如 Redis）超时或异常时是否放行。 默认 `false`（fail-closed，返回 503）：已注销或被踢下线的 token 不会因为黑名单存储故障而重新生效。 对可用性要求高于撤销实时性的系统可以显式改为 `true`，此时异常只记录告警日志与治理指标。 |  | `chaos-autoconfigure` |
| `chaos.security.token.opaque.cache-max-size` | `Integer` | `10000` | Introspection 本地缓存最大条目数，默认 10000。 |  | `chaos-autoconfigure` |
| `chaos.security.token.opaque.cache-ttl` | `Duration` | `30s` | Introspection 成功结果的本地缓存有效期，默认 30 秒；实际 TTL 取该值与 token exp 的较小值，设为 0 关闭缓存。 缓存会让已撤销 token 在 TTL 内继续可用，开启撤销黑名单检查可以弥补。 |  | `chaos-autoconfigure` |
| `chaos.security.token.opaque.connect-timeout` | `Duration` | `1s` | Introspection HTTP 连接超时时间，默认 1 秒（Servlet 资源服务）。 |  | `chaos-autoconfigure` |
| `chaos.security.token.opaque.read-timeout` | `Duration` | `3s` | Introspection 调用超时时间，默认 3 秒；Servlet 作为读取超时，WebFlux 与网关作为整体调用超时。 |  | `chaos-autoconfigure` |
| `chaos.security.token.type` | `TokenType` | `jwt` | 访问令牌校验模式：`jwt`（自包含本地验签）或 `opaque`（集中式远程内省）。 | `jwt`, `opaque` | `chaos-autoconfigure` |

## chaos.service

| 配置项 | 类型 | 默认值 | 说明 | 可选值 | 所属 artifact |
| --- | --- | --- | --- | --- | --- |
| `chaos.service.context-propagation.micrometer-enabled` | `Boolean` | `false` | 是否把 chaos 上下文注册到 Micrometer Context Propagation（ContextRegistry）。 开启后 Reactor、CompletableFuture（配合 ContextExecutorService）等非 TaskExecutor 异步边界 也能传播 trace、租户和用户上下文。默认关闭：chaos 恢复快照时会整体恢复 MDC， 与 Micrometer Tracing 自带的 MDC 管理同时启用时需要先验证日志字段是否符合预期。 |  | `chaos-autoconfigure` |
| `chaos.service.file-task.bucket` | `String` |  | 结果文件存放的 bucket；不配置时不启用文件任务。 |  | `chaos-autoconfigure` |
| `chaos.service.file-task.cleanup-batch-size` | `Integer` | `100` | 单轮清理过期文件任务的最大条数。 |  | `chaos-autoconfigure` |
| `chaos.service.file-task.cleanup-interval` | `Duration` | `15m` | 后台周期回收僵死任务与清理过期文件任务的间隔；非正值时关闭周期调度。 |  | `chaos-autoconfigure` |
| `chaos.service.file-task.concurrency` | `Integer` | `2` | 同时执行的任务数。导出通常占用数据库连接与内存，按实例规格设置。 |  | `chaos-autoconfigure` |
| `chaos.service.file-task.instance-id` | `String` |  | 当前服务节点的稳定实例标识（可选，例如 StatefulSet Pod 名）；配置后节点重启可立即回收自身遗留任务。 |  | `chaos-autoconfigure` |
| `chaos.service.file-task.max-import-bytes` | `Integer` |  | 基于 `ExcelFileTaskHelper` 的异步导入文件最大字节数（默认 20 MiB）。 |  | `chaos-autoconfigure` |
| `chaos.service.file-task.ops-endpoint.enabled` | `Boolean` | `false` | 是否启用 `/actuator/chaosFileTasks` 运维端点，默认关闭。 |  | `chaos-autoconfigure` |
| `chaos.service.file-task.pending-stale-after` | `Duration` | `2h` | 排队中（`PENDING`）任务多久未开始执行视为排队超时中断；默认大于 `staleAfter`， 避免多实例滚动重启时误杀其他健康节点刚入队的任务。 |  | `chaos-autoconfigure` |
| `chaos.service.file-task.queue-capacity` | `Integer` | `100` | 排队任务上限，超过后拒绝提交。 |  | `chaos-autoconfigure` |
| `chaos.service.file-task.retention` | `Duration` | `7d` | 终态任务（`SUCCEEDED` / `FAILED`）及其对象存储结果文件的保留时长。 |  | `chaos-autoconfigure` |
| `chaos.service.file-task.stale-after` | `Duration` | `30m` | 执行中（`RUNNING`）任务多久未更新视为已中断。 |  | `chaos-autoconfigure` |
| `chaos.service.file-task.store` | `String` | `memory` | 任务存储：memory（仅开发，重启丢失）或 jdbc（使用 chaos_file_task 表）。 |  | `chaos-autoconfigure` |
| `chaos.service.file-task.table-name` | `String` | `chaos_file_task` | JDBC 存储的表名。 |  | `chaos-autoconfigure` |
| `chaos.service.notify.async-max-concurrency` | `Integer` | `64` | 异步发送（NotificationService.sendAsync）同时在发送的通知数上限，超出的进入等待队列。小于 1 时按 1 处理。 |  | `chaos-autoconfigure` |
| `chaos.service.notify.async-queue-capacity` | `Integer` | `1024` | 异步发送等待队列的容量；并发与队列都满时新的异步发送被拒绝（返回的句柄以 NotificationRejectedException 异常完成）。 0 表示不排队，负数按 0 处理。队列在内存中，进程退出即丢失，不能丢的通知使用可靠发送。 |  | `chaos-autoconfigure` |
| `chaos.service.notify.backoff-ms` | `Long` | `200` | 开启通知重试时的固定退避间隔（毫秒）。 |  | `chaos-autoconfigure` |
| `chaos.service.notify.mail-from` | `String` |  | 邮件发件人地址；SMTP 连接由 spring.mail.* 配置。 |  | `chaos-autoconfigure` |
| `chaos.service.notify.max-attempts` | `Integer` | `3` | 开启通知重试时的最大尝试次数（含首次发送）。 |  | `chaos-autoconfigure` |
| `chaos.service.notify.outbox-enabled` | `Boolean` | `false` | 是否启用可靠发送（`NotificationService.sendReliably`）：通知随业务事务写入 outbox，提交后发送并重试。 需要 chaos-mq 与 JDBC outbox 表。 |  | `chaos-autoconfigure` |
| `chaos.service.notify.push-enabled` | `Boolean` | `true` | 是否在存在 `PushRelay` Bean 时自动注册站内实时推送渠道（`push`）。 |  | `chaos-autoconfigure` |
| `chaos.service.notify.retry-enabled` | `Boolean` | `false` | 是否开启通知发送失败自动重试。 |  | `chaos-autoconfigure` |
| `chaos.service.notify.webhook-endpoints` | `Map<String,WebhookEndpoint>` |  | Webhook 端点：端点名 → 地址与签名密钥。发送时 recipients 填端点名。 |  | `chaos-autoconfigure` |
| `chaos.service.notify.webhook-timeout` | `Duration` | `5s` | Webhook 请求的连接与读取超时。 |  | `chaos-autoconfigure` |
| `chaos.service.retry.backoff-ms` | `Long` | `100` | 固定退避间隔，单位毫秒。 |  | `chaos-autoconfigure` |
| `chaos.service.retry.max-attempts` | `Integer` | `3` | 最大尝试次数（包含首次执行）。 |  | `chaos-autoconfigure` |

## chaos.storage

| 配置项 | 类型 | 默认值 | 说明 | 可选值 | 所属 artifact |
| --- | --- | --- | --- | --- | --- |
| `chaos.storage.allowed-content-types` | `List<String>` |  | 允许上传的 contentType 白名单，支持 `image/*` 通配；为空表示不限制普通类型。HTML、XML 与所有 `*+xml` （含 SVG）、JavaScript 等浏览器会执行脚本的类型只有在这里逐项列出才允许上传（通配符与空白名单都不放行）； 上传未给出 contentType 时按对象 key 的扩展名推断。 |  | `chaos-autoconfigure` |
| `chaos.storage.local-cleanup.enabled` | `Boolean` | `true` | 是否定期清理本地对象存储的残留暂存文件与超时未完成的分片上传。 |  | `chaos-autoconfigure` |
| `chaos.storage.local-cleanup.interval` | `Duration` | `1h` | 清理间隔；应用启动后一分钟内（不超过该间隔）执行第一轮。 |  | `chaos-autoconfigure` |
| `chaos.storage.local-cleanup.stale-after` | `Duration` | `24h` | 暂存文件或分片上传超过该时长没有变动才视为残留并删除，应明显大于单次上传可能持续的时间。 |  | `chaos-autoconfigure` |
| `chaos.storage.local-root-path` | `String` | `""` | 当 `chaos.storage.provider=local` 时使用的本地可信存储根目录路径。 |  | `chaos-autoconfigure` |
| `chaos.storage.max-object-size` | `DataSize` |  | 单个对象最大大小，例如 `20MB`；为空表示不限制。大小未知的流式上传会在读取超限时中断。 |  | `chaos-autoconfigure` |
| `chaos.storage.minio.access-key` | `String` |  | 访问密钥。 |  | `chaos-storage` |
| `chaos.storage.minio.endpoint` | `String` |  | 服务端地址。 |  | `chaos-storage` |
| `chaos.storage.minio.secret-key` | `String` |  | 访问密钥 Secret。 |  | `chaos-storage` |
| `chaos.storage.oss.access-key-id` | `String` |  | 访问密钥。 |  | `chaos-storage` |
| `chaos.storage.oss.access-key-secret` | `String` |  | 访问密钥 Secret。 |  | `chaos-storage` |
| `chaos.storage.oss.endpoint` | `String` |  | OSS endpoint。 |  | `chaos-storage` |
| `chaos.storage.presigned-attachment` | `Boolean` | `true` | MinIO / OSS 预签名下载地址是否强制 `Content-Disposition: attachment`，让浏览器下载而不是在存储域名下直接渲染。 需要在浏览器中内联预览（如图片直链在新标签打开）时可关闭；` ` 等嵌入方式不受影响。 |  | `chaos-autoconfigure` |
| `chaos.storage.presigned-put-enabled` | `Boolean` | `false` | 是否允许签发预签名 PUT 直传地址（ObjectStorageClient#presignedPutUrl）。直传不经过应用服务， max-object-size 与内容类型嗅探都无法在上传时生效，开启后业务必须在上传完成后用 stat 复核再登记对象。 |  | `chaos-autoconfigure` |
| `chaos.storage.provider` | `Provider` | `none` | 默认对象存储 provider；未设置时不自动注册 ObjectStorageClient。 | `none`, `local`, `minio`, `oss` | `chaos-autoconfigure` |
| `chaos.storage.sniff-content-type` | `Boolean` | `true` | 是否读取文件头按魔数核对内容类型：声明为 PNG、JPEG、GIF、WebP、PDF、GZIP、ZIP（含 docx/xlsx 等）而文件头不符时拒绝上传， 内容实际是 HTML、SVG、XML 或可执行文件时按嗅探出的类型走 allowed-content-types 校验。 关闭后只校验客户端声明的 contentType。 |  | `chaos-autoconfigure` |

## chaos.tenant

| 配置项 | 类型 | 默认值 | 说明 | 可选值 | 所属 artifact |
| --- | --- | --- | --- | --- | --- |
| `chaos.tenant.enabled` | `Boolean` | `true` | 是否启用租户治理自动装配。 |  | `chaos-autoconfigure` |
| `chaos.tenant.fail-closed` | `Boolean` | `true` | 租户状态未知、缺失或不可访问时是否拒绝请求。 |  | `chaos-autoconfigure` |
| `chaos.tenant.filter.enabled` | `Boolean` | `false` | 是否在业务服务中启用租户状态校验过滤器（Servlet 注册 `TenantAccessServletFilter`， WebFlux 注册响应式过滤器；网关使用 `chaos.gateway.tenant.*`）。 默认关闭；启用前需要接入真实的 TenantStatusProvider，并确认租户 ID 来自认证结果。 |  | `chaos-autoconfigure` |
| `chaos.tenant.filter.exclude-paths` | `List<String>` |  | 不校验租户的路径（Ant 风格），例如 `/actuator/**`、登录接口。 |  | `chaos-autoconfigure` |
| `chaos.tenant.platform-tenant-id` | `String` | `""` | 平台租户标识；配置为非空白值时自动注册 `PlatformTenantContext` 与基于策略映射的 `ConfigurableTenantAccessAuthorizer`，替代默认的套餐配额判定器。 |  | `chaos-autoconfigure` |
| `chaos.tenant.policy.denied-error-code` | `String` | `""` | 策略拒绝时抛出的自定义业务错误码（例如 `COMMON_TENANT_ACCESS_FORBIDDEN`）； 留空时默认使用框架内置的 `COMMON_FORBIDDEN`。 |  | `chaos-autoconfigure` |
| `chaos.tenant.policy.denied-message` | `String` | `""` | 策略拒绝时的默认提示文案；仅在配置了 `denied-error-code` 且本项非空时生效。 |  | `chaos-autoconfigure` |
| `chaos.tenant.policy.enforce` | `Boolean` |  | 是否强制拒绝不满足策略的请求；未配置（`null`）时沿用 `chaos.tenant.fail-closed`。 关闭时仅记录拒绝告警日志并放行，用于灰度迁移期观察。 |  | `chaos-autoconfigure` |
| `chaos.tenant.policy.interceptor-order` | `Integer` |  | MVC 策略拦截器顺序，默认为 `Ordered#HIGHEST_PRECEDENCE` 以尽量早于业务拦截器执行。 |  | `chaos-autoconfigure` |
| `chaos.tenant.policy.mappings` | `Map<String,PolicyKind>` |  | 策略名到 `ConfigurableTenantAccessAuthorizer.PolicyKind` 的映射表； 仅在配置了 `chaos.tenant.platform-tenant-id` 时生效。留空时默认提供 `PLATFORM`/`ORGANIZATION`/`SHARED`/`PUBLIC` 四项标准映射。 YAML 中包含大写与下划线的键名建议使用方括号包裹（如 `"[PUBLIC_READ]": SHARED`）以保持原样。 |  | `chaos-autoconfigure` |
| `chaos.tenant.redis-status.cache-max-size` | `Integer` | `10000` | 每个实例最多缓存的租户数。 |  | `chaos-autoconfigure` |
| `chaos.tenant.redis-status.cache-ttl` | `Duration` | `30s` | 本地缓存时长，决定租户停用后最多多久生效。 |  | `chaos-autoconfigure` |
| `chaos.tenant.redis-status.enabled` | `Boolean` | `false` | 是否从 Redis 读取租户状态，替代默认的空实现。 |  | `chaos-autoconfigure` |
| `chaos.tenant.redis-status.invalidation-channel` | `String` | `chaos:tenant:status:invalidate` | 失效通知的 Redis 频道，须与租户中心发布时使用的一致，不受 `chaos.redis.key-prefix` 影响。 |  | `chaos-autoconfigure` |
| `chaos.tenant.redis-status.invalidation-enabled` | `Boolean` | `true` | 是否订阅失效通知。租户中心写入新状态后向频道发布租户 ID，各实例立即清掉本地缓存，不必等 cache-ttl 过期。 |  | `chaos-autoconfigure` |
| `chaos.tenant.redis-status.key-prefix` | `String` | `""` | 租户状态的 key 前缀，后接租户 ID；启用时必填，须与租户中心写入的一致，不受 `chaos.redis.key-prefix` 影响。 |  | `chaos-autoconfigure` |
| `chaos.tenant.redis-status.stale-if-error-ttl` | `Duration` | `10m` | Redis 读取失败时沿用最近一次已知状态的最长时间，避免 Redis 抖动让全平台请求被拒绝；设为 0 不沿用。 没有可沿用的值时返回 503 而不是 403。 |  | `chaos-autoconfigure` |

## chaos.time

| 配置项 | 类型 | 默认值 | 说明 | 可选值 | 所属 artifact |
| --- | --- | --- | --- | --- | --- |
| `chaos.time.zone-id` | `ZoneId` | `Asia/Shanghai` | 业务日期和本地日期时间使用的时区，默认中国标准时间。 |  | `chaos-autoconfigure` |

## chaos.web

| 配置项 | 类型 | 默认值 | 说明 | 可选值 | 所属 artifact |
| --- | --- | --- | --- | --- | --- |
| `chaos.web.dict.enabled` | `Boolean` | `true` | 是否为标注 `@Dict` 的响应字段追加 `<字段名>Label`。 |  | `chaos-web` |
| `chaos.web.dict.endpoint-enabled` | `Boolean` | `false` | 是否开放字典查询接口 GET /api/dicts/items?type=，供前端渲染选项；需要登录访问。 |  | `chaos-web` |
| `chaos.web.dict.enums` | `Map<String,String>` |  | 枚举字典：字典类型 → 实现 DictEnum 的枚举类全名，如 order_status: com.acme.order.OrderStatus。 |  | `chaos-web` |
| `chaos.web.error-status.default-status` | `Integer` | `400` | 命中前缀但未匹配任何精确或后缀规则时的默认 HTTP 状态码，默认 400。 |  | `chaos-web` |
| `chaos.web.error-status.enabled` | `Boolean` | `false` | 是否自动注册基于前缀与后缀约定的 `ErrorCodeHttpStatusMapper`。 |  | `chaos-web` |
| `chaos.web.error-status.exact-statuses` | `Map<String,Integer>` |  | 精确错误码到 HTTP 状态码（400-599）的覆写映射，优先级最高； YAML 中包含大写与下划线的键名建议使用方括号包裹（如 `"[ORDER_STAGE_FORBIDDEN]": 409`）。 |  | `chaos-web` |
| `chaos.web.error-status.prefixes` | `List<String>` |  | 归属本服务的业务错误码前缀列表（例如 `COMMON_`、`REPORT_`）；未匹配前缀的错误码交由框架默认规则处理。 |  | `chaos-web` |
| `chaos.web.error-status.suffix-statuses` | `Map<String,Integer>` |  | 自定义错误码后缀到 HTTP 状态码（400-599）的覆写映射，优先于内置后缀约定（按后缀长度降序匹配）； YAML 中包含前导下划线的键名建议使用方括号包裹（如 `"[_LIMIT_EXCEEDED]": 413`）。 |  | `chaos-web` |
| `chaos.web.fail-on-null-for-primitives` | `Boolean` |  | 是否在 JSON 反序列化时拒绝缺失或 `null` 的 Java 原生类型字段（`boolean`/`int`/`long`）。 Jackson 3 将 `FAIL_ON_NULL_FOR_PRIMITIVES` 默认值由 Jackson 2 的 `false` 改为 `true`， 会导致未显式传递可选原始字段的既有 HTTP JSON 契约反序列化失败。Chaos 默认将其关闭（`false`）以保持兼容； 若需严格模式可显式配置 `chaos.web.fail-on-null-for-primitives=true` 或 `spring.jackson.deserialization.fail-on-null-for-primitives=true`。 @since 4.3.0 |  | `chaos-web` |
| `chaos.web.forwarding.trust-baggage-headers` | `Boolean` | `false` | 是否无条件接受入站 tracestate / baggage 请求头。默认 false：只接受 trusted-proxies 中的对端传入的值， 其余来源的值丢弃后不再向下游转发。服务间直连且没有配置 trusted-proxies 时，按需开启或把对端网段加入 trusted-proxies。 |  | `chaos-web` |
| `chaos.web.forwarding.trust-gray-header` | `Boolean` | `false` | 是否无条件信任入站 `X-Gray-Tag` 灰度请求头（即使直连对端未配置在 `#trustedProxies` 中）。 默认 `false`：默认仅当请求来自 `#trustedProxies` 中的可信代理时才采纳灰度头； 内网直连调试或全链路灰度联调时可显式开启。 |  | `chaos-web` |
| `chaos.web.forwarding.trust-identity-headers` | `Boolean` | `false` | 是否信任可信代理透传的 `X-User-Id`/`X-Tenant-Id` 身份请求头。 默认 `false`。开启后仍要求直连对端命中 `#trustedProxies`， 且上游网关必须先删除外部请求携带的同名请求头。 |  | `chaos-web` |
| `chaos.web.forwarding.trusted-proxies` | `List<String>` |  | 可信反向代理地址（精确 IP 或 CIDR），只有直连地址命中时才解析 X-Forwarded-For / X-Real-IP；Servlet、WebFlux、网关与授权服务器共用，默认为空表示不信任任何转发头。 | `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`, `127.0.0.1/32` | `chaos-autoconfigure` |
| `chaos.web.i18n.default-locale` | `String` | `""` | 固定使用的语言标签，例如 `zh-CN`、`en`。 留空时按请求语言解析（Spring MVC 默认读取 `Accept-Language`，客户端未声明时取服务端默认语言）。 只对内部系统、或产品明确只提供单一语言时才需要固定。 | ``, `zh-CN`, `en` | `chaos-web` |
| `chaos.web.i18n.enabled` | `Boolean` | `true` | 是否启用错误文案国际化。 关闭后框架直接使用错误码默认消息和内置英文提示，不做任何 `MessageSource` 查找。 |  | `chaos-web` |
| `chaos.web.idempotent.enabled` | `Boolean` | `true` | 是否启用请求幂等校验：Servlet 栈校验标注 `@Idempotent` 的接口，WebFlux 栈校验携带幂等请求头的写请求。 |  | `chaos-web` |
| `chaos.web.idempotent.header-name` | `String` | `Idempotency-Key` | 携带客户端幂等请求键的 HTTP 请求头名。 |  | `chaos-web` |
| `chaos.web.idempotent.include-payload-digest` | `Boolean` | `false` | 是否校验请求载荷指纹（查询参数、表单参数与请求体的 SHA-256），默认关闭。开启后同一幂等键携带不同载荷 再次提交返回 422（COMMON_IDEMPOTENT_PAYLOAD_MISMATCH），而不是作为新请求执行。 |  | `chaos-web` |
| `chaos.web.idempotent.key-prefix` | `String` | `chaos:web-reactive:idempotent:` | WebFlux 栈原生 Reactive Redis 幂等仓储的 key 前缀（Servlet 栈的幂等 key 由 chaos-redis 仓储决定）。 |  | `chaos-web-reactive` |
| `chaos.web.idempotent.max-local-keys` | `Integer` | `10000` | 默认内存幂等仓储最多保留的 key 数。 |  | `chaos-web` |
| `chaos.web.idempotent.max-payload-digest-size` | `DataSize` | `1MB` | 开启载荷指纹时请求体的最大摘要长度。指纹覆盖完整请求体，不做截断：超过该大小的幂等请求直接返回 413 （COMMON_PAYLOAD_TOO_LARGE），而不是只对前缀求摘要后把不同载荷误判为同一请求。请求体在校验前会整段缓存在内存中。 |  | `chaos-web` |
| `chaos.web.idempotent.methods` | `List<String>` |  | 需要做幂等校验的 HTTP 方法列表，不在列表中的请求直接放行。 |  | `chaos-web` |
| `chaos.web.idempotent.replay.enabled` | `Boolean` | `false` | 是否回放首次响应。 默认关闭，保持"重复请求返回 409"的既有行为。开启后 `@Idempotent` 接口的重复请求 会直接返回首次执行的状态码与响应体，并带上 `Idempotency-Replayed: true` 响应头。 开启需要付出两项成本：写请求的响应体会被缓存一份用于采集，以及每个幂等请求多一次快照查询。 |  | `chaos-web` |
| `chaos.web.idempotent.replay.max-body-size` | `DataSize` | `64KB` | 单次响应体最大缓存大小，超过则不保存快照，该 key 的重复请求退回 409。 |  | `chaos-web` |
| `chaos.web.idempotent.replay.max-local-records` | `Integer` | `1000` | 内存响应快照存储最多保留的条数，仅在没有 Redis 实现时生效。 |  | `chaos-web` |
| `chaos.web.idempotent.replay.stored-headers` | `List<String>` | `Location` | 需要一并回放的响应头。 默认只有 `Location`：创建类接口的资源地址在响应头里，不回放就无法与首次响应等价。 其余响应头由本次请求重新生成，回放旧值会产生误导。 | `Location` | `chaos-web` |
| `chaos.web.idempotent.ttl` | `Duration` | `5m` | 幂等 key 保留时间。 |  | `chaos-web` |
| `chaos.web.max-string-length` | `Integer` | `0` | Jackson 允许读取的最大字符串长度；非正数表示沿用 Jackson 默认值。 |  | `chaos-web` |
| `chaos.web.open-api.group` | `String` |  | 分组名称；为空时不注册分组文档。 |  | `chaos-web` |
| `chaos.web.open-api.paths` | `List<String>` |  | 分组匹配的路径模式。 |  | `chaos-web` |
| `chaos.web.push.connection-timeout` | `Duration` | `30m` | 单个连接的最长时长，到期后浏览器 EventSource 自动重连。 |  | `chaos-web` |
| `chaos.web.push.enabled` | `Boolean` | `false` | 是否开启 SSE 推送：注册 GET /api/push/connect 与 PushService。多实例部署需要 chaos-redis-starter 转发消息。 |  | `chaos-web` |
| `chaos.web.push.heartbeat-interval` | `Duration` | `25s` | 心跳间隔，应小于网关、Nginx、负载均衡的空闲超时。 |  | `chaos-web` |
| `chaos.web.push.max-connections-per-user` | `Integer` | `5` | 同一用户在本实例上的最大连接数（多个标签页），超过时关闭最早的连接。 |  | `chaos-web` |
| `chaos.web.push.max-total-connections` | `Integer` | `10000` | 本实例允许同时保持的全局最大 SSE 连接数，超出时拒绝新连接返回 429。 |  | `chaos-web` |
| `chaos.web.push.ticket-ttl` | `Duration` | `30s` | 一次性短期 SSE 连接票据（`POST /api/push/tickets`）的有效期。 |  | `chaos-web` |
| `chaos.web.rate-limit.default-permits-per-second` | `Integer` | `100` | 默认每秒许可数，在 `@RateLimit` 未指定阈值或 `mode=GLOBAL` 时生效。 |  | `chaos-web` |
| `chaos.web.rate-limit.enabled` | `Boolean` | `true` | 是否启用限流拦截器。 |  | `chaos-web` |
| `chaos.web.rate-limit.exclude-paths` | `List<String>` |  | 不参与 Web 限流拦截的路径模式（Ant 风格），例如健康检查、OpenAPI 与错误页。 |  | `chaos-web` |
| `chaos.web.rate-limit.fail-open` | `Boolean` | `false` | 底层限流存储（如 Redis）异常时是否降级放行。默认拒绝（返回 429）：放行意味着打挂 Redis 就能关掉防刷。 4.4.0 之前默认放行；只读接口可以用 @RateLimit(onError = ALLOW) 单独放行。 |  | `chaos-web` |
| `chaos.web.rate-limit.key-prefix` | `String` | `chaos:web-reactive:rate-limit:` | WebFlux 栈原生 Reactive Redis 限流器的 key 前缀（Servlet 栈的限流 key 由 chaos-redis 限流器决定）。 |  | `chaos-web-reactive` |
| `chaos.web.rate-limit.max-local-keys` | `Integer` | `10000` | 默认内存限流器最多保留的 key 数。 |  | `chaos-web` |
| `chaos.web.rate-limit.mode` | `RateLimitMode` | `annotation-only` | 限流生效模式（仅 Servlet 栈）：ANNOTATION_ONLY 只对标注 `@RateLimit` 的方法/类限流；GLOBAL 对所有未排除路径 应用默认阈值。WebFlux 栈没有 `@RateLimit` 注解，始终按 GLOBAL 方式对未排除路径限流。 |  | `chaos-web` |
| `chaos.web.request-timing-enabled` | `Boolean` | `true` | 是否输出结构化访问与耗时日志；Servlet、WebFlux 与网关共用。 |  | `chaos-autoconfigure` |
| `chaos.web.response-wrap-enabled` | `Boolean` | `true` | 是否启用统一响应包装。 |  | `chaos-web` |
| `chaos.web.response-wrap-exclude-paths` | `List<String>` |  | 跳过统一响应自动包装的请求路径模式（Ant 风格）。 |  | `chaos-web` |
| `chaos.web.safe-long-serialization` | `Boolean` |  | 是否把超过 JavaScript 安全整数范围（`±(2^53 - 1)`）的 Long 序列化为字符串，避免前端精度丢失。 默认开启（Servlet 与 WebFlux 一致，自 4.2.0 起）：雪花 ID 等大整数以字符串输出，范围内的数值仍是数字。 需要保持旧 JSON 契约（大 Long 输出为数字）时显式配置 `false`。 |  | `chaos-web` |
| `chaos.web.trace-enabled` | `Boolean` | `true` | 是否启用 trace 过滤器。 |  | `chaos-web` |
| `chaos.web.xss-enabled` | `Boolean` |  | 是否启用输入端 XSS 处理（处理策略见 `xss-mode`；WebFlux 栈同时输出基础安全响应头）。 未配置时按运行栈取默认值：Servlet 为 `false`（输入端转义会污染入库数据且无法覆盖 JSON 请求体， 推荐在输出端按上下文编码），WebFlux 为 `true`（拒绝模式只拦截可疑查询参数，不改写数据）。 |  | `chaos-web` |
| `chaos.web.xss-exclude-paths` | `List<String>` |  | XSS 过滤排除路径（Ant 风格），匹配的路径不做 XSS 转义。 |  | `chaos-web` |
| `chaos.web.xss-mode` | `XssMode` |  | 输入端 XSS 处理策略：REJECT 检测查询参数中的 HTML 标签、事件属性与脚本伪协议并返回 400； ESCAPE 对查询参数、表单参数与非协议请求头做 HTML 转义。未配置时 Servlet 为 ESCAPE、WebFlux 为 REJECT； Servlet 栈只支持 ESCAPE，配置 REJECT 会在启动时报错。 |  | `chaos-web` |
