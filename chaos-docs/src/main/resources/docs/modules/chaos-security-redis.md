# chaos-security-redis

## 职责

> 相关能力：[开放 API 签名与防重放](../capabilities/api-signature.md)（`RedisNonceStore` 多实例防重放）

安全领域的 Redis 适配，集中在本模块而不是散落在各自动装配里：

| 包 | 内容 |
| --- | --- |
| `com.chaos.security.redis.token` | `RedisJwtRevocationService`：全框架唯一的 JWT 黑名单实现 |
| `com.chaos.security.redis.access` | `RedisAuthorizationPolicySource`：从 Redis 读取 ABAC 策略，改策略不重启 |
| `com.chaos.security.redis.authorization` | 授权服务器 Redis 存储：`RedisOAuth2AuthorizationService`、`RedisRegisteredClientRepository`、`RedisOAuth2AuthorizationConsentService`、`RedisAuthorizationSessionRegistry`、`RedisAuthorizationKickoutService`、`RedisCaptchaStore`、`RedisLoginFailureLimiter` |

依赖 `chaos-security-api`；`chaos-authorization`、`spring-data-redis` 为 optional。

## JWT 黑名单统一实现

授权服务器写入、资源服务器与网关读取同一个 key：`chaos:security:jwt:blacklist:<tokenId>`（纯字符串，基于 `StringRedisTemplate`，
Lettuce 与 Redisson 连接工厂都可用）。

统一使用 `StringRedisTemplate`：若授权服务器用 `RedisTemplate<Object,Object>` 写入，key 会被 JDK 序列化，资源服务器按字符串读取永远查不到，
导致“注销后 token 仍然可用”。2.0 删除了 `RedisTemplateJwtRevocationService`，三方统一使用 `RedisJwtRevocationService`，
并由集成测试验证一个客户端写入的记录另一个客户端可见。

## 动态授权策略

`chaos.security.access.policy-source=redis` 后，策略以 JSON 数组存在 `chaos:security:access:policies`（可配置），
字段与 `chaos.security.access.policies` 配置一致，可直接用 redis-cli 修改，`policy-cache-ttl` 内生效。

拉取失败（网络抖动、有人把 JSON 写坏）时保留上一份快照并打告警日志——策略是拒绝规则的载体，清空等于悄悄放行。
详见[访问控制](../capabilities/access-control.md)。

## 授权服务器会话存储

- OAuth2 会话（`OAuth2Authorization`、`RegisteredClient`）使用独立的 `RedisTemplate`，值序列化器为带 `ObjectInputFilter`
  白名单的 JDK 序列化器（`RedisSerializationSupport.AUTHORIZATION_FILTER_PATTERN`，只允许 `java.**`、Spring Security、Nimbus 与 `com.chaos.**`），
  与业务 `RedisTemplate` 的 JSON 序列化互不影响。
- token 索引 key 存 token 的 SHA-256 摘要而不是明文，通过 `SCAN` / `MONITOR` 无法直接拿到可用的 token；
  读取时兼容升级前的明文 key，滚动升级期间已登录用户不会掉线。
- 已轮换的 refresh token 被重放时（`chaos.authorization.refresh-token.security-enabled` 与 `audit-replay-enabled` 默认开启），
  吊销该 token 族并写入 `AUTH_REFRESH_REPLAY` 审计事件。轮换记录保存在授权服务器实例内存中：多实例部署时，
  重放请求落到未处理过该次轮换的实例只记录审计、不吊销。

## 使用

- `chaos-security-starter`、`chaos-gateway-starter` 已包含本模块，引入 `chaos-redis-starter`（或 Spring Data Redis）后自动装配黑名单实现。
- 授权服务器使用 Redis 存储：`chaos-authorization-starter` + Redis，按 `chaos.authorization.client.store-type`、`chaos.authorization.token.type`、`chaos.authorization.kickout.session-registry-type` 等配置为 `redis`（完整列表见 Configuration Index）。
- 本模块不包含通用 Redis 能力；锁、幂等、限流等在 [chaos-redis](chaos-redis.md)，`chaos-redis` 不得包含安全概念（架构测试规则 4）。

更多说明见 [chaos-security](chaos-security.md)。
