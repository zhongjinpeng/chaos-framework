# chaos-framework 配置索引

## 使用原则

- 所有 framework 配置统一使用 `chaos.*` 前缀。
- 业务系统优先通过 starter 引入能力，避免直接依赖 autoconfigure。
- 生产环境建议保留 fail-closed / fail-fast 类配置，只有迁移期或压测隔离环境才临时放宽。
- 密钥、token、验证码、连接串等敏感配置必须通过配置中心或密钥系统注入，不写入代码仓库。
- 生产环境监控与运维端点统一收敛至独立内部管理端口（`management.server.port: 9090`，不经外部 Ingress 暴露）；主业务端口默认仅开放 `/actuator/health/**`。
- 精确的属性说明以 IDE 中的配置元数据（`spring-configuration-metadata.json`）为准，本表只列关键项和风险。
- 全部配置项（名称、类型、默认值、说明、可选值）见自动生成的 [Configuration Reference](configuration-reference.md)；按场景复制即用的开发 / 生产配置见 [配置模板](templates/README.md)。

## 生产安全与启动诊断

| 前缀 | 模块 | 关键配置 | 默认值 | 风险提示 |
| --- | --- | --- | --- | --- |
| `chaos.production-safety` | chaos-autoconfigure（support 包；web/web.reactive/security/tenant/gateway/mybatis/process/storage/number/service 等自动装配共用） | `enabled`、`production-mode`、`profiles`、`fail-fast`、`allow-unsafe-defaults` | `true`、空（按 profile 判断）、`prod,production,prd`、`true`、`false` | 生产模式下检测 `NoopJwtRevocationService`、`NoopTenantStatusProvider`、`NoopDataScopeProvider`、`InMemoryRateLimiter`、`InMemoryIdempotentRepository`、`InMemoryProcessStore`、`LocalObjectStorageClient`、`InMemorySequenceStore`、网关缺失 `issuer-uri`/`audiences` 等兜底实现或脆弱配置，**默认抛异常阻断启动**。`fail-fast=false` 降级为告警；`allow-unsafe-defaults=true` 仅用于迁移期 |
| `chaos.diagnostics` | chaos-autoconfigure（diagnostics 包） | `startup-report.enabled`、`startup-report.level`、`startup-report.identifiers`、`runtime-health.include-configuration-details`、`web-stack-check.enabled`、`outbox-schema-check.enabled` | `true`、`info`、空、`true`、`true`、`true` | 启动日志输出运行摘要和有效诊断；`/actuator/health` 的 `chaosRuntime` 组件返回完整诊断报告及已脱敏配置明细；Servlet 应用混入 `chaos-gateway` 时阻断启动；JDBC outbox 缺表时输出带建表脚本路径的 WARN。详见 [diagnostics.md](diagnostics.md) |
| `chaos.authorization.production-safety` | chaos-authorization | `enabled`、`production-mode`、`profiles`、`fail-fast`、`allow-*` | `true`、空、`prod,production,prd`、`true`、全部 `false` | 检查 localhost issuer、`{noop}` client secret、memory client、临时生成 JWK、内存授权仓储/会话索引、Noop JWT 撤销、Noop 互踢、空审计，**默认阻断启动**；逐项放行用 `allow-memory-client-store`、`allow-memory-authorization-store`、`allow-memory-session-registry`、`allow-generated-jwk`、`allow-noop-client-secret`、`allow-localhost-issuer`、`allow-noop-jwt-revocation-service`、`allow-noop-kickout-service`、`allow-noop-audit-publisher` |

## Web（Servlet / WebFlux）与 OpenAPI

| 前缀 | 模块 | Starter | 关键配置 | 默认值 | 风险提示 |
| --- | --- | --- | --- | --- | --- |
| `chaos.web` | chaos-web | chaos-web-starter | `response-wrap-enabled`、`trace-enabled`、`request-timing-enabled`、`safe-long-serialization`、`max-string-length`、`xss-enabled`、`xss-exclude-paths` | `true`、`true`、`true`、`false`、`0`、**`false`**、空 | `safe-long-serialization=true` 将超出 JS 安全整数的 `Long` 转为字符串；XSS 输入端转义默认关闭，推荐输出端编码 |
| `chaos.web.forwarding` | chaos-web | chaos-web-starter | `trusted-proxies`、`trust-identity-headers`、`trust-gray-header` | 空、`false`、`false` | 只有直连对端命中 `trusted-proxies`（IP/CIDR）时才解析 `X-Forwarded-For`；`X-User-Id`/`X-Tenant-Id`/`X-Gray-Tag` 默认**不信任**，开启前必须保证网关已剔除外部同名头 |
| `chaos.web.rate-limit` | chaos-web | chaos-web-starter | `enabled`、`mode`、`default-permits-per-second`、`fail-open`、`exclude-paths`、`max-local-keys` | `true`、`annotation-only`、`100`、`true`、空、`10000` | 默认仅对标注 `@RateLimit` 的方法/类生效；生产多实例须配合 `chaos-redis-starter` |
| `chaos.web.idempotent` | chaos-web | chaos-web-starter | `ttl`、`include-payload-digest`、`max-local-keys` | `5m`、`false`、`10000` | 异常或 ≥400 响应按持有者令牌 `release(key, ownerToken)` 安全释放占位；开启 `include-payload-digest` 时将查询串与请求体 SHA-256 纳入幂等键 |
| `chaos.web.idempotent.replay` | chaos-web | chaos-web-starter | `enabled`、`max-body-size`、`stored-headers`、`max-local-records` | **`false`**、`64KB`、`Location`、`1000` | 开启后通过有界流式缓冲 `BoundedBodyCaptureResponseWrapper` 采集同步及 `CompletableFuture`/`DeferredResult` 异步响应并回放（超限自动跳过，防大文件导出 OOM） |
| `chaos.web.i18n` | chaos-web | chaos-web-starter | `enabled`、`default-locale` | `true`、空（按 `Accept-Language`） | 内置 `chaos-core` 中英文双语资源包；单一语言内部系统可固定 `default-locale` |
| `chaos.web.dict` | chaos-web | chaos-web-starter | `endpoint-enabled`、`enums` | `false`、空 | 注册 `DictEnum` 枚举字典映射并按需开放登录态 `GET /api/dicts/items?type=` |
| `chaos.web.push` | chaos-web | chaos-web-starter | `enabled`、`ticket-ttl`、`heartbeat-interval`、`connection-timeout`、`max-connections-per-user`、`max-total-connections` | `false`、`30s`、`25s`、`30m`、`5`、`10000` | 开启后提供 `POST /api/push/tickets` 一次性票据兑换与 `GET /api/push/connect`（支持 `Last-Event-ID` 补发）；多实例需 `chaos-redis-starter` |
| `chaos.web.open-api` | chaos-web | chaos-web-starter | `group`、`paths` | 空、空 | SpringDoc 接口分组配置 |
| `chaos.openapi.oauth2` | chaos-autoconfigure | chaos-web-starter / chaos-cloud-reactive-starter | `enabled`、`client-id`、`client-secret`、`token-url-base`、`schemes`、`scopes` | `false`、`gateway-injected`、`gateway-injected`、`""` | 仅限开发/测试环境开启；`client-secret` 会下发给浏览器，严禁配置真实客户端密钥 |
| `chaos.web.reactive` | chaos-web-reactive | chaos-cloud-reactive-starter | `enabled`、`response-wrap-enabled`、`response-wrap-exclude-paths`、`trace-enabled`、`request-timing-enabled`、`xss-enabled`、`rate-limit.*`、`idempotent.*` | `true`、`true`、空、`true`、`true`、`true`、100 req/s、10m | 面向 WebFlux 业务服务（Gateway 存在时自动让位）；支持全信号 MDC 桥接、Redisson/ReactiveRedis 限流与幂等、`@Sensitive` 脱敏及 OpenAPI 包装 |
| `chaos.web.reactive.forwarding` | chaos-web-reactive | chaos-cloud-reactive-starter | `trusted-proxies`、`trust-identity-headers`、`trust-gray-header` | 空、`false`、`false` | WebFlux 可信代理与身份/灰度头信任边界，规则与 Servlet 一致 |
| `chaos.web.reactive.security` | chaos-web-reactive | chaos-cloud-reactive-starter | `enabled`、`token-type`、`permit-all`、`jwt.*`、`opaque-token.*` | `false`、`jwt`、`/actuator/health/**` | WebFlux 响应式 Bearer 资源服务器（支持 JWT 验签 + Redis 黑名单撤销与 Opaque 远程内省） |
| `chaos.web.reactive.client` | chaos-web-reactive | chaos-cloud-reactive-starter | `enabled`、`load-balanced-enabled`、`resilience.*` | `true`、`true`、`enabled=true` | 为 `WebClient.Builder` 及 `@LoadBalanced WebClient.Builder` 自动挂载链路/身份/灰度透传与断路器/舱壁保护 |

## 应用服务、租户、特性、单号与流程

| 前缀 | 模块 | Starter | 关键配置 | 默认值 | 风险提示 |
| --- | --- | --- | --- | --- | --- |
| `chaos.service.retry` | chaos-autoconfigure | chaos-application-starter | `max-attempts`、`backoff-ms` | `3`、`100` | 业务异常（`BizException`）不应重试 |
| `chaos.service.context-propagation` | chaos-autoconfigure | chaos-application-starter | `micrometer-enabled` | `false` | 开启后注册到 Micrometer `ContextRegistry` |
| `chaos.service.file-task` | chaos-autoconfigure | chaos-application-starter + chaos-storage-starter | `bucket`、`store`、`table-name`、`concurrency`、`queue-capacity`、`max-import-bytes`、`stale-after`、`pending-stale-after`、`retention`、`ops-endpoint.enabled` | 空（不启用）、`memory`、`chaos_file_task`、`2`、`100`、`20MB`、`30m`、`2h`、`7d`、`false` | 生产必须配置 `store=jdbc`（执行 `db/chaos-file-task-schema-*.sql`）与共享对象存储；`ops-endpoint.enabled` 控制 `/actuator/chaosFileTasks` |
| `chaos.service.notify` | chaos-autoconfigure | chaos-application-starter | `mail-from`、`webhook-endpoints`、`webhook-timeout`、`push-enabled`、`retry-enabled`、`max-attempts`、`backoff-ms` | 空、空、`5s`、`true`、`false`、`3`、`200` | 统一支持邮件、HMAC 签名 Webhook 与站内 SSE 实时推送渠道，可按需开启发送失败自动重试 |
| `chaos.feature` | chaos-autoconfigure | 任意含 autoconfigure 的 starter | `flags`（`enabled`、`tenants`、`users`、`percentage`） | 空（未配置视为关闭） | 支持 Nacos / `@RefreshScope` 动态热更新及规则删除清理 |
| `chaos.number` | chaos-autoconfigure | chaos-application-starter / chaos-redis-starter | `store`、`rules`、`zone`、`jdbc.table-name`、`jdbc.step` | `memory`、空、系统时区、`chaos_sequence`、`100` | `store=memory` 仅限开发（生产阻断启动）；生产选 `redis`（需开启 AOF）或 `jdbc`（多方言号段表 `db/chaos-sequence-schema-*.sql`） |
| `chaos.tenant` | chaos-autoconfigure | chaos-tenant-starter / chaos-web-service-starter | `enabled`、`fail-closed` | `true`、`true` | 生产须提供真实 `TenantStatusProvider`（支持套餐特性校验 `@RequireTenantAccess(feature = ...)`） |
| `chaos.tenant.servlet-filter` | chaos-autoconfigure | chaos-web-service-starter | `enabled`、`exclude-paths` | `false`、空 | Servlet 服务入口租户状态准入与歧义路径拦截 |
| `chaos.tenant.reactive-filter` | chaos-autoconfigure | chaos-cloud-reactive-starter | `enabled`、`exclude-paths` | `false`、空 | WebFlux 响应式服务入口租户状态准入校验 |
| `chaos.time` | chaos-autoconfigure | 任意 Chaos starter | `zone-id` | `Asia/Shanghai` | 统一应用 `Clock` 与业务日期时区 |
| `chaos.job` / `chaos.job.lock` | chaos-autoconfigure | chaos-application-starter | `enabled`、`scheduling-enabled`、`lock.key-prefix`、`lock.lease-time`、`lock.min-hold-time` | `true`、`true`、`chaos:job:`、空（watchdog 续期）、`1s` | 多实例互斥依赖 `DistributedLock`；使用外部调度中心时关闭 `scheduling-enabled` |
| `chaos.process` | chaos-autoconfigure | chaos-process-starter | `enabled`、`engine`、`table-prefix`、`overdue.*`、`ops-endpoint.enabled` | `true`、`memory`、`chaos_process_`、`overdue.enabled=true(1m)`、`false` | `engine=memory` 仅限开发（生产阻断）；生产设置 `engine=jdbc` 并执行 `db/chaos-process-schema-{mysql,postgresql,h2}.sql`；超时扫描支持 `ProcessTimeoutPolicy` 自动动作 |
| `chaos.process.saga` | chaos-autoconfigure | chaos-process-starter | `store`、`table-name`、`recovery-enabled`、`recovery-interval`、`stale-after`、`max-attempts` | `none`、`chaos_saga_instance`、`true`、`30s`、`5m`、`5` | 涉及跨服务资金/库存的 Saga 必须配置 `store=jdbc` 以开启持久化与多实例崩溃恢复补偿；`stale-after` 必须大于单步最大耗时 |

## 安全与授权中心

| 前缀 | 模块 | Starter | 关键配置 | 默认值 | 风险提示 |
| --- | --- | --- | --- | --- | --- |
| `chaos.security` | chaos-security | chaos-security-starter | `enabled`、`permit-all`、`http-basic-enabled`、`token.type` | `true`、`/actuator/health/**`、`false`、`jwt` | 默认匿名白名单仅含健康检查，Swagger / OpenAPI 与 `/actuator/prometheus` 默认不对外匿名开放 |
| `chaos.security.access` | chaos-security | chaos-security-starter | `admin-roles`、`wildcard-permission-enabled`、`role-hierarchy`、`combining-algorithm`、`policies`、`policy-source`、`policy-redis-key`、`policy-cache-ttl`、`policy-snapshot-path` | `admin`、`true`、空、`deny-overrides`、空、`config`、`chaos:security:access:policies`、`30s`、空 | 动态策略（`policy-source=redis`）缓存 TTL 到期后若远端拉取失败按 **fail-closed 拒绝**，不再无限期延用过期旧策略 |
| `chaos.security.jwt` | chaos-security | chaos-security-starter | `revocation-check-enabled`、`revocation-fail-open` | `true`、`false` | 撤销存储异常时默认 fail-closed 返回 503；生产无 Redis 黑名单时阻断启动 |
| `chaos.security.opaque-token` | chaos-security | chaos-security-starter | `introspection-uri`、`client-id`、`client-secret`、`cache-ttl`、`cache-max-size`、`connect-timeout`、`read-timeout` | 空、空、空、`30s`、`10000`、`1s`、`3s` | 集中式引用令牌内省配置；配置了 `introspection-uri` 但缺凭据时启动直接报错 |
| `chaos.security.api-signature` | chaos-security | chaos-security-starter | `enabled`、`paths`、`window`、`max-body-bytes`、`credential-source`、`credential-redis-key-prefix`、`clients` | `false`、`/open/**`、`5m`、`1MB`、`config`、`chaos:security:api-signature:credential:`、空 | 开放 API HMAC-SHA256 验签与 Nonce 防重放；多实例须配 `chaos-security-redis` 提供 `RedisNonceStore` |
| `chaos.security.service-delegation` | chaos-security | chaos-security-starter | `enabled`、`paths`、`required-scope`、`callers`、`tenant-header`、`operator-header`、`require-operator`、`max-body-bytes` | `false`、`/internal/**`、`internal.delegate`、空、空、空、`true`、不限 | 配置化自动装配 `ServiceDelegationFilter`（`ServiceTokenGuard` 同时支持 JWT 与 Opaque 模式） |
| `chaos.authorization` | chaos-authorization | chaos-authorization-starter | `issuer`、`access-token-ttl`、`refresh-token-ttl`、`reuse-refresh-tokens`、`session-endpoint.enabled` | `http://localhost:9000`、`2h`、`30d`、`false`、`false` | 生产必须替换 `issuer`；`session-endpoint.enabled=true` 开启 `/actuator/chaosAuthSessions` |
| `chaos.authorization.token` / `consent` | chaos-authorization | chaos-authorization-starter | `token.type`、`token.redis-key-prefix`、`consent.store-type` | `jwt`、`chaos:authorization`、`auto` | CLI 默认生产体制为 `token.type=jwt` + Redis 黑名单；集中式引用令牌备选为 `token.type=redis` |
| `chaos.authorization.jwk` / `jwt` | chaos-authorization | chaos-authorization-starter | `store-type`、`redis-key`、`cache-ttl`、`public-key-location`、`private-key-location`、`key-id`、`previous-public-keys` | `local`、`chaos:authorization:jwk:set`、`1m`、空 | 多实例集群推荐 `store-type=redis`（`RedisJwkSource` 共享密钥集与平滑热轮换）或挂载固定 PEM + `previous-public-keys` |
| `chaos.authorization.client` | chaos-authorization | chaos-authorization-starter | `store-type`、`registrations`、`id`、`secret`、`redis-key-prefix` | `memory`、空、`chaos-client`、`{noop}chaos-secret` | 生产推荐 `store-type=jdbc`（多方言脚本 `db/chaos-authorization-schema-{mysql,postgresql,h2}.sql`，支持 `registrations` 幂等种子化）或 `redis` |
| `chaos.authorization.grant` / `sms` / `captcha` | chaos-authorization | chaos-authorization-starter | `grant.default-password-enabled`、`grant.default-sms-enabled`、`sms.enabled`、`sms.send-endpoint-enabled`、`sms.send-cooldown`、`sms.require-captcha`、`captcha.enabled` | `true`、`true`、`false`、`false`、`60s`、`false`、`false` | 提供 `SmsSender` Bean 自动激活多租户短信验证码存储与冷却限频；图形验证码需 Redis |
| `chaos.authorization.login-lock` / `refresh-token` / `kickout` / `logout` | chaos-authorization | chaos-authorization-starter | `login-lock.*`、`refresh-token.security-enabled`、`refresh-token.redis-key-prefix`、`kickout.*`、`logout.*` | 锁定 `true(5次/15m)`、防重放 `true`、互踢 `false`、注销 `true` | Refresh Token 轮换写入 Redis 跨实例防重放墓碑，检测到重放立即吊销整个令牌家族并联动写入 JWT 黑名单 |
| `chaos.authorization.rate-limit` | chaos-authorization | chaos-authorization-starter | `enabled`、`fail-open`、`redis-key-prefix`、`sms-send.per-ip/per-mobile/global`、`login.grant-types/per-ip/global`、`captcha.per-ip/global` | `true`、`true`、`chaos:authorization:rate-limit`、`10/1m`、`10/1h`、`1000/1m`、`[password,sms_code]`、`60/1m`、关闭、`30/1m`、关闭 | 认证端点按客户端 IP（可信代理解析）/ 手机号 / 全局配额，超限返回 429；优先复用分布式 `RateLimiter`，其次 StringRedisTemplate，最后内存 |

## 网关与跨服务调用

| 前缀 | 模块 | Starter | 关键配置 | 默认值 | 风险提示 |
| --- | --- | --- | --- | --- | --- |
| `chaos.gateway` | chaos-gateway | chaos-gateway-starter | `auth-enabled`、`token.type`、`whitelist`、`blacklist`、`trusted-proxies`、`internal-headers`、`reject-ambiguous-path` | `true`、`jwt`、`/actuator/health/**`、空、空、`X-User-Id,X-Tenant-Id,X-Gray-Tag`、`true` | 默认白名单不含 `/actuator/prometheus`；入站身份与灰度头无条件剥离；歧义路径直接拒绝 |
| `chaos.gateway.gray` | chaos-gateway | chaos-gateway-starter | `gray-enabled`、`gray.allow-external-gray-tag`、`gray.rules` | `true`、**`false`**、空 | `GrayTagFilter`（顺序 `+45`）默认剥离外部 `X-Gray-Tag` 防伪造，按租户/用户/路径/请求头规则染色后透传 |
| `chaos.gateway.jwt` | chaos-gateway | chaos-gateway-starter | `validation-enabled`、`revocation-check-enabled`、`jwk-set-uri`、`issuer-uri`、`audiences`、`jws-algorithms`、`clock-skew` | `true`、`true`、空、空、空、`RS256`、`60s` | 生产模式未配置 `issuer-uri`、`audiences` 或缺少 Redis 黑名单时**默认阻断启动** |
| `chaos.gateway.opaque-token` | chaos-gateway | chaos-gateway-starter | `introspection-uri`、`client-id`、`client-secret`、`cache-ttl`、`cache-max-size`、`timeout` | 空、空、空、`30s`、`10000`、`3s` | 网关引用令牌内省配置（注意前缀为 `chaos.gateway.opaque-token.*`） |
| `chaos.gateway.oauth2-clients` | chaos-gateway | chaos-gateway-starter | `<name>.client-id`、`<name>.client-secret`、`<name>.allowed-grant-types` | `password,refresh_token,authorization_code,sms_code` | 为前端登录路由代注入保密客户端凭据，默认禁止外部借网关凭据换取 `client_credentials` |
| `chaos.gateway.tenant` | chaos-gateway | chaos-gateway-starter | `enabled`、`fail-closed`、`header-name`、`allow-authenticated-tenant-selection` | `true`、`true`、`X-Tenant-Id`、**`false`** | 无租户 claim 的已认证 token 携带 `X-Tenant-Id` 默认返回 403；平台管理员切租户须显式开启 `allow-authenticated-tenant-selection=true` |
| `chaos.gateway.access` | chaos-gateway | chaos-gateway-starter | `enabled`、`rules`、`admin-roles`、`policies`、`policy-source`、`policy-redis-key`、`policy-cache-ttl`、`policy-snapshot-path` | `false`、空、空、空、`config`、`chaos:security:access:policies`、`30s`、空 | 网关粗粒度 RBAC/ABAC（支持从 Redis 动态热加载策略；存在规则且路径歧义时直接拒绝） |
| `chaos.gateway.cors` | chaos-gateway | chaos-gateway-starter | `enabled`、`allowed-origins`、`allowed-methods`、`allow-credentials` | `false`、空、空、`true` | 开启时必须配置精确域名，禁止通配 `*` 配合凭据 |
| `chaos.gateway.rate-limit` / `resilience` / `fallback` / `nacos-routes` | chaos-gateway | chaos-gateway-starter | `rate-limit.*`、`resilience.*`、`fallback.*`、`nacos-routes.*` | 限流 `false`、弹性 `true`、降级 `true`、动态路由 `false` | SSE / WebSocket 长连接自动豁免信号量并发舱壁，避免长连接耗尽路由并发配额 |
| `chaos.cloud.gray` | chaos-autoconfigure | chaos-cloud-starter / chaos-cloud-reactive-starter | `enabled`、`metadata-key` | `true`、`chaos.gray` | `GrayTagServiceInstanceListSupplier` 优先匹配灰度元数据实例，目标服务无灰度节点时平滑回退基线实例 |
| `chaos.cloud.feign` / `resilience` | chaos-autoconfigure | chaos-cloud-starter | `feign.unwrap-result`、`resilience.enabled`、`resilience.services.<name>.*` | `true`、`true`、空 | 分离维护 `feign` 与 `http-client`（含 `ServiceRestClients`）弹性注册表，支持按目标服务名精细覆盖超时/熔断/舱壁 |
| `chaos.nacos` | chaos-autoconfigure | chaos-cloud-nacos-starter | `enabled`、`data-id-prefix`、`group`、`metadata-prefix` | `true`、`chaos`、`DEFAULT_GROUP`、`chaos` | 多环境必须隔离 Nacos `namespace` |

## 数据访问、缓存、可靠消息、审计与对象存储

| 前缀 | 模块 | Starter | 关键配置 | 默认值 | 风险提示 |
| --- | --- | --- | --- | --- | --- |
| `chaos.mybatis` | chaos-mybatis | chaos-mybatis-starter | `db-type`、`pagination.max-limit`、`optimistic-lock.enabled`、`slow-sql.enabled`、`slow-sql.threshold` | `mysql`、`500`、`true`、`true`、`500ms` | PostgreSQL 等非 MySQL 库必须显式设置 `db-type` |
| `chaos.mybatis.id-generator` | chaos-mybatis | chaos-mybatis-starter | `node-allocation`、`worker-id`、`datacenter-id`、`lease-time`、`namespace` | **`auto`**、空、空、`30s`、应用名 | `auto` 在存在 Redisson 时自动通过 Redis 租约分配唯一节点并在租约失效时拒绝发号；生产无 Redis 时必须静态指定唯一 `worker-id` |
| `chaos.mybatis.tenant` | chaos-mybatis | chaos-mybatis-starter | `enabled`、`column`、`missing-tenant-behavior`、`id-pattern`、`routing-enabled`、`schema-prefix`、`default-schema` | `true`、`tenant_id`、`deny`、`[A-Za-z0-9_.:@-]{1,128}`、`false`、`""`、`""` | 开启 `routing-enabled=true` 支持 `DATABASE` / `SCHEMA` 物理隔离动态路由（此时自动跳过行级 `tenant_id` 追加；与全局 `read-write` 互斥） |
| `chaos.mybatis.data-scope` | chaos-mybatis | chaos-mybatis-starter | `enabled`、`empty-condition-behavior`、`standard-provider.enabled`、`standard-provider.role-scopes`、`standard-provider.scopes` | `true`、`deny`、`false` | 开启 `standard-provider.enabled=true` 即可通过配置启用 `ALL` / `DEPT_IN` / `DEPT` / `SELF` 标准数据权限 |
| `chaos.mybatis.encryption` | chaos-mybatis | chaos-mybatis-starter | `enabled`、`primary-key-id`、`keys`、`blind-index-key`、`plaintext-fallback` | `false`、空、空、空、`false` | AES-256-GCM 字段加密、`@BlindIndex` HMAC-SHA256 盲索引自动填充与 `FieldReencryptionService` 轮换重加密；`blind-index-key` 一旦启用不可更换 |
| `chaos.mybatis.read-write` | chaos-mybatis | chaos-mybatis-starter | `enabled`、`replicas` | `false`、空 | 只读事务路由到副本轮询；不可与 `chaos.mybatis.tenant.routing-enabled=true` 同时开启 |
| `chaos.redis` | chaos-autoconfigure | chaos-redis-starter | `key-prefix`、`tenant-isolation-enabled`、`global-cache-names` | `""`、**`true`**、空 | 默认注册 `TenantAwareCacheKeyStrategy` 按租户隔离缓存键；公共字典等跨租户缓存名列入 `global-cache-names`；JWT 黑名单由 `chaos-security-redis` 跨服务共享，不受 `key-prefix` 影响 |
| `chaos.redis.two-level-cache` | chaos-autoconfigure | chaos-redis-starter | `enabled`、`l1-max-size`、`l1-ttl`、`l2-ttl`、`l2-ttl-jitter-factor`、`cache-null-values`、`null-value-ttl`、`single-flight`、`broadcast-invalidation` | `false`、`10000`、`5m`、`30m`、`0.1`、`true`、`30s`、`true`、`true` | 开启后自动启用 Spring Cache、`TransactionalCacheSynchronizer`（事务提交后失效广播、回滚清本地缓存）、空值独立短 TTL 与 L2 防雪崩随机抖动 |
| `chaos.mq.publisher` / `outbox` | chaos-autoconfigure | chaos-mq-starter | `publisher.send-timeout`、`outbox.enabled`、`outbox.table-name`、`outbox.dispatcher.*`、`outbox.cleanup.*`、`outbox.health.*`、`outbox.ops-endpoint.enabled` | `10s`、`true`、`chaos_mq_outbox`、派发 `true`、清理 `true(7d)`、健康 `true`、运维端点 `false` | 需先执行 `db/chaos-mq-outbox-schema-{mysql,postgresql,h2}.sql`；暴露 `chaos.mq.outbox.pending` 与 `chaos.mq.outbox.dead.letter` Gauge |
| `chaos.mq.consumer` | chaos-autoconfigure | chaos-mq-starter | `idempotent-enabled`、`group`、`idempotent-ttl`、`processing-ttl`、`kafka-auto-wrap`、`kafka-error-handler.*`、`trust-context-headers`、`trusted-topics` | `true`、应用名、`1d`、`5m`、`true`、`enabled=false`、`true`、空（全部受信） | 默认为 Spring Kafka 监听容器自动织入上下文恢复与消费幂等拦截器；可按需开启重试与 `.DLT` 死信转发；外部可投递的 topic 应排除在 `trusted-topics` 之外，避免伪造租户 / 用户头 |
| `chaos.audit` / `chaos.audit.jdbc` | chaos-autoconfigure | chaos-audit-starter / chaos-web-service-starter | `enabled`、`operation-log-enabled`、`async.enabled`、`jdbc.enabled`、`jdbc.table-name`、`jdbc.retention`、`jdbc.query-endpoint.enabled` | `true`、`true`、`false`、`false`、`chaos_audit_event`、空、`false` | 多方言建表脚本 `db/chaos-audit-schema-{mysql,postgresql,h2}.sql`；开启 JDBC 落库时强烈建议同时开启 `async.enabled=true`（事务内 SUCCESS 事件由 `TransactionalAuditDeferral` 延迟至提交后入队） |
| `chaos.storage` | chaos-autoconfigure | chaos-storage-starter | `provider`、`local-root-path`、`max-object-size`、`allowed-content-types`、`minio.*`、`oss.*` | `none`、`""`、空、空 | `provider=local` 标注 `@UnsafeForProduction` 仅限本地开发；`allowed-content-types` 配 `image/*` 通配时仍强制拦截 SVG/HTML 等可执行脚本内容 |
