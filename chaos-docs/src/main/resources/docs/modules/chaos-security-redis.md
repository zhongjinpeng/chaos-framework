# chaos-security-redis

## 职责

> 相关能力：[开放 API 签名与防重放](../capabilities/api-signature.md)（`RedisNonceStore` 多实例防重放与 `RedisApiCredentialProvider` 动态凭据）

安全领域的 Redis 适配，集中在本模块而不是散落在各自动装配或通用 `chaos-redis` 里：

| 包 | 内容 |
| --- | --- |
| `com.chaos.security.redis.token` | `RedisJwtRevocationService`：全框架唯一的跨栈 JWT 黑名单实现 |
| `com.chaos.security.redis.access` | `RedisAuthorizationPolicySource`：从 Redis 动态读取 ABAC 策略（Servlet 资源服务器与 Gateway 共用） |
| `com.chaos.security.redis.signature` | `RedisNonceStore`（开放 API 签名防重放）、`RedisApiCredentialProvider`（动态开放 API 调用方凭据） |
| `com.chaos.security.redis.authorization` | 授权服务器 Redis 存储：`RedisOAuth2AuthorizationService`、`RedisRegisteredClientRepository`、`RedisOAuth2AuthorizationConsentService`、`RedisAuthorizationSessionRegistry`、`RedisAuthorizationKickoutService`、`RedisCaptchaStore`、`RedisLoginFailureLimiter`、`RedisSmsVerificationCodeStore`、`RedisRefreshTokenTombstoneStore`、`RedisJwkSource`、`RedisMfaChallengeStore`（两步验证，4.4.0+） |

依赖 `chaos-security-api`；`chaos-authorization`、`spring-data-redis` 为 optional。

## JWT 黑名单统一实现

授权服务器写入、Servlet 资源服务器、WebFlux 业务服务与 API 网关读取同一个 key：`chaos:security:jwt:blacklist:<tokenId>`（纯字符串，基于 `StringRedisTemplate`，Lettuce 与 Redisson 连接工厂都可用）。

统一使用 `StringRedisTemplate` 明文 key，彻底避免 JDK 序列化 key 与字符串读取不一致的问题，并由 Testcontainers 集成测试验证跨客户端写入立即可见。

## 动态授权策略（TTL 到期拉取失败 fail-closed）

`chaos.security.access.policy-source=redis`（或网关 `chaos.gateway.access.policy-source=redis`）后，策略以 JSON 数组存储在 `chaos:security:access:policies`（可配置），字段结构与配置文件中的 `access.policies` 一致，更新后在 `policy-cache-ttl`（默认 `30s`）内生效。

**故障安全边界**：本地缓存在 `policy-cache-ttl` 有效期内直接命中内存快照；**一旦缓存 TTL 到期且重新从 Redis 拉取或解析策略失败，立即按 fail-closed 拒绝访问，不再自动延长或无限期复用已过期的旧快照**，避免紧急下发的 DENY 封禁策略因 Redis 故障或坏配置被静默绕过。详见 [访问控制](../capabilities/access-control.md)。

## 授权服务器会话、JWK 与 Refresh Token 防重放墓碑

- **白名单反序列化隔离**：OAuth2 会话（`OAuth2Authorization`、`RegisteredClient`）使用独立的 `RedisTemplate`，值序列化器为带 `ObjectInputFilter` 白名单的受限序列化器（`RedisSerializationSupport.AUTHORIZATION_FILTER_PATTERN`，只允许 `java.**`、Spring Security、Nimbus 与 `com.chaos.**`），与业务 JSON `RedisTemplate` 互不干扰。
- **Token 摘要索引**：token 索引 key 存 token 的 SHA-256 摘要而不是明文，通过 `SCAN` / `MONITOR` 无法拿到可用明文 token。
- **跨实例 Refresh Token 防重放墓碑与家族联动拉黑**：当 `reuse-refresh-tokens=false` 轮换 refresh token 时，旧 refresh token 的摘要会写入 Redis 共享重放墓碑（前缀 `chaos:authorization:refresh-tombstone`）。无论攻击者将已轮换的旧 refresh token 重放到集群中的**哪一个**授权服务器实例，都会立即命中 Redis 墓碑，**当场吊销该授权会话家族（删除最新 refresh/access 授权）并将关联 access token 同步写入 `RedisJwtRevocationService` 黑名单**，同时记录 `auth.refresh.replay` 审计事件。
- **集群共享 JWK 热轮换**：配置 `chaos.authorization.jwk.store-type=redis` 时，多实例授权服务器共享 Redis 中的 JWKSet（`chaos:authorization:jwk:set`），支持在线热轮换签名密钥而无需重启节点。

## 使用

- `chaos-security-starter`、`chaos-gateway-starter`、`chaos-cloud-reactive-starter`、`chaos-authorization-starter` 已包含本模块，配置 Redis 连接后自动装配。
- 本模块不包含通用业务缓存或分布式锁能力；锁、幂等、限流、两级缓存位于 [chaos-redis](chaos-redis.md)，`chaos-redis` 不得包含任何安全领域概念（架构测试规则 4）。

更多说明见 [chaos-security](chaos-security.md) 与 [chaos-authorization](chaos-authorization.md)。
