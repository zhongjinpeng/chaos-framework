# 升级指南

1.0.0 是 chaos-framework 的首个发布版本，没有更早的发布版本需要升级。本文包含两部分：

- [生产环境接入清单](#生产环境接入清单)：框架默认值偏向安全，首次上线前逐项核对。
- [旧配置键迁移](#旧配置键迁移)：使用过发布前内部构建的项目，按对照表改写配置键。

以后每个版本需要动手的升级步骤追加在本文，行为变化的完整列表见仓库根目录 `CHANGELOG.md`。

## 生产环境接入清单

下面每一项没有配置好时，服务可能启动失败，或请求被拒绝。

1. **Redis 反序列化**：用 `RedisTemplate<String, Object>` 或 `@Cacheable` 保存业务对象时，把业务包登记到 `chaos.redis.serializer.allowed-packages`。
2. **租户隔离**：所有表默认都按租户隔离。确实全局共享的表写进 `chaos.mybatis.tenant.ignore-tables`，不要按前缀忽略 `sys_`。
3. **生产环境识别**：激活的 profile 不在非生产列表（`dev`、`local`、`test`、`ci` 等）时按生产对待，会执行生产安全检查。
   检查项与放行方式见 [诊断](diagnostics.md)。
4. **超级管理员**：默认角色是 `platform:super-admin`。要用其他角色时配置 `chaos.security.access.admin-roles`（网关为 `chaos.gateway.access.admin-roles`）。
5. **消息消费**：消费逻辑要用到租户、用户上下文时，收发双方配置同一个 `chaos.mq.context-signature.secret`，或把内部 topic 写进
   `chaos.mq.consumer.trusted-topics`。见 [chaos-mq](modules/chaos-mq.md)。
6. **定时任务**：用到 `DistributedJobRunner` 时引入 `chaos-redis-starter` 提供分布式锁。
7. **服务间调用**：目标是完整域名时，登记到 `chaos.cloud.feign.identity-header-hosts`，否则不发送用户与租户请求头。
8. **资源服务器**：生产环境配置 JWT 的 `issuer-uri` 与 `audiences`，或使用 opaque token 内省。
9. **授权服务器**：Redis JWK 配置加密密钥 `chaos.authorization.jwk.redis-encryption-key`；`{bcrypt}` 客户端密钥必须是合法摘要；
   部署在代理后面时配置 `chaos.authorization.trusted-proxies`。
10. **限流**：限流存储故障时默认拒绝请求。更看重可用性的接口用 `@RateLimit(onError = ALLOW)`，或把对应的 `fail-open` 设为 `true`。

## 旧配置键迁移

发布前的内部构建用过一批已改名或删除的配置键。**旧键不再兼容**：启动时只要 Environment 中还有下表中的旧键（含 `audiences[0]` 这类
列表 / Map 子键与 `CHAOS_..._...` 环境变量写法），就抛出 `ChaosDiagnosticException` 并逐条列出“旧键 → 新键”或删除说明。

### 迁移步骤

1. 用脚本改写配置文件（先 `--dry-run` 看改动；支持 `application*.yml` / `*.yaml` / `*.properties`，传目录时递归查找，跳过 `target`）：

   ```bash
   python3 scripts/migrate-config.py --dry-run src/main/resources
   python3 scripts/migrate-config.py src/main/resources
   ```

   脚本读取与启动检查相同的映射表 `chaos-autoconfigure/src/main/resources/META-INF/chaos/renamed-properties.properties`：
   改名的键连同注释和子键一起移动，目标键已存在时保留已有值并输出 `WARN`；删除的键输出 `WARN` 和替代方式；
   授权服务器配额的 `limit` / `window` 合并成一行（只配了一半时另一半取原默认值）；授权服务器的 `allow-*` 放行开关为 `true`
   时写进 `chaos.production-safety.allowed-unsafe-defaults`。
2. 配置中心（Nacos 等）、Kubernetes ConfigMap、环境变量、启动参数里的旧键脚本覆盖不到，按下表手工修改。
3. 启动一次：仍有旧键时启动失败，报错里列出每个旧键的来源（文件或属性源）。

### 授权服务器 JWK 存储

| 旧键 | 新键 |
| --- | --- |
| `chaos.authorization.jwt.store-type` | `chaos.authorization.jwk.store-type` |
| `chaos.authorization.jwt.redis-key` | `chaos.authorization.jwk.redis-key` |
| `chaos.authorization.jwt.cache-ttl` | `chaos.authorization.jwk.cache-ttl` |
| `chaos.authorization.jwt` | 删除。JWK 存储配置统一为 `chaos.authorization.jwk.*` |

同时配置了两组键时，迁移脚本保留 `jwk.*` 的值并输出 `WARN`。请确认保留的 `redis-key` 与线上 Redis 中实际使用的 key 一致，
否则授权服务器会生成新的签名密钥，已签发的令牌全部验签失败。

### 对照表（169 条）

“删除”的键没有新键，按说明处理；整组规则（如 `chaos.gateway.jwt`）只匹配表中没有逐条列出的子键。

#### 1. Web 通用能力：Servlet 与 WebFlux 共用 chaos.web.*

| 旧键 | 新键 / 处理方式 |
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

| 旧键 | 新键 / 处理方式 |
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

| 旧键 | 新键 / 处理方式 |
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

| 旧键 | 新键 / 处理方式 |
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

| 旧键 | 新键 / 处理方式 |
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

| 旧键 | 新键 / 处理方式 |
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

| 旧键 | 新键 / 处理方式 |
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
