# 开放 API 签名与防重放

给第三方系统调用的接口不使用登录 token，而是用 AppKey + HMAC-SHA256 签名认证，并用时间戳 + nonce 防重放。

## 组成

| 类型 | 模块 | 说明 |
| --- | --- | --- |
| `ApiSignatures` | chaos-security-api | 待签名串与签名算法，服务端与客户端 SDK 共用 |
| `ApiSignatureVerifier` | chaos-security-api | 校验请求头、时间窗口、凭据、签名与 nonce |
| `ApiCredentialProvider` | chaos-security-api / chaos-security-redis | 按 AppKey 查凭据；支持 `StaticApiCredentialProvider`（配置）与 `RedisApiCredentialProvider`（Redis 动态凭据） |
| `NonceStore` | chaos-security-api / chaos-security-redis | 默认 `InMemoryNonceStore`（仅开发）；引入 `chaos-redis-starter` 后为 `RedisNonceStore` |
| `ApiSignatureFilter` | chaos-security | 资源服务器过滤器，加在 `BearerTokenAuthenticationFilter` 之前 |
| `ApiSignatureBodyCachingFilter` | chaos-security | 自动注册，排在 Spring Boot `FormContentFilter` 之前：只对签名路径上带齐签名头的请求缓存请求体（不超过 `max-body-bytes`），签名过滤器复用缓存字节。签名的表单 POST 仍能读到参数，签名的 PUT/PATCH/DELETE 表单不会因请求体被 `FormContentFilter` 先读走而验签失败 |

## 签名规则

请求头：

| 头 | 内容 |
| --- | --- |
| `X-App-Key` | 调用方标识 |
| `X-Timestamp` | 毫秒时间戳，与服务端时间相差不超过 `window`（默认 5 分钟） |
| `X-Nonce` | 8–64 位 `[A-Za-z0-9_-]` 随机串，同一 AppKey 在两倍窗口内不能重复 |
| `X-Signature` | `Base64(HMAC-SHA256(secret, 待签名串))` |

待签名串为以下 7 行，以 `\n` 连接：

```text
POST
/open/orders/create
source=partner
partner-a
1764921600000
8f14e45fceea167a
<请求体 SHA-256 十六进制小写，空请求体为 e3b0c442...b855>
```

第 3 行是规范化查询串：参数解码后按名称、值升序排列，再按 RFC 3986 编码（空格为 `%20`）；没有参数时为空行。
Java 客户端直接使用 `ApiSignatures`：

```java
String bodyHash = ApiSignatures.sha256Hex(body);
String canonical = ApiSignatures.canonicalString("POST", "/open/orders/create", "source=partner",
        appKey, String.valueOf(System.currentTimeMillis()), nonce, bodyHash);
String signature = ApiSignatures.sign(secret, canonical);
```

## 接入

```yaml
chaos:
  security:
    api-signature:
      enabled: true
      paths:
        - /open/**
      window: 5m
      max-body-bytes: 1048576
      clients:
        - app-key: partner-a
          secret: ${PARTNER_A_SECRET}
          tenant-id: tenant-a
          permissions:
            - order:read
```

- 命中 `paths` 的请求以签名代替 Bearer token：签名通过后调用方以 `LoginUser(userId = "app:partner-a", tenantId, permissions)`
  进入业务代码，`@RequireAccess`、租户隔离、审计照常生效；签名失败直接返回 401，错误码见下表。
- 这些路径**不需要**加入 `chaos.security.permit-all`。
- 请求体会读入内存计算摘要，超过 `max-body-bytes` 直接拒绝；文件上传类接口不要放在签名路径下。
- **在线动态开通与停用凭据**：将 `chaos.security.api-signature.credential-source` 设为 `redis`（默认 key 前缀 `chaos:security:api-signature:credential:`）即可启用 `RedisApiCredentialProvider`，无需重启实例即可在线下发、轮换或即时停用第三方 AppKey；需要对接自有租户开放平台表时，也可自行注册 `ApiCredentialProvider` Bean（建议带短期本地缓存）。
- **吊销优先于静态配置**：Redis 模式下 `credentials` 静态列表只是兜底，仅当 Redis 中**完全没有**该 AppKey 的键时才查询。
  吊销 AppKey 请调用 `RedisApiCredentialProvider.revoke(appKey)`（`delete(appKey)` 等价），或直接写入墓碑：
  `SET chaos:security:api-signature:credential:<appKey> '{"appKey":"<appKey>","revoked":true}'`；
  墓碑立即生效且压过同名静态凭据。**不要**用 `DEL` 吊销：键被删除后同名静态凭据会重新生效。
  吊销后应在下次发布时从静态配置中移除该 AppKey；确需恢复静态凭据时再调用 `purge(appKey)`（物理删除键）。

| 错误码 | 原因 |
| --- | --- |
| `API_SIGNATURE_MISSING_UNAUTHORIZED` | 缺少请求头，或时间戳、nonce 格式错误 |
| `API_SIGNATURE_EXPIRED_UNAUTHORIZED` | 时间戳超出窗口，通常是客户端时钟不准 |
| `API_SIGNATURE_INVALID_UNAUTHORIZED` | AppKey 不存在、已停用、签名不一致，或请求体超过上限 |
| `API_SIGNATURE_REPLAYED_UNAUTHORIZED` | nonce 已使用 |

## 生产要求与边界

- 验签时 nonce 存储、凭据源等基础设施异常返回 503，不按签名错误返回 401，调用方应按可重试错误处理。

- 必须引入 `chaos-redis-starter`：内存 nonce 存储无法阻止请求被转发到另一个实例后重放，生产模式下开启签名而只有内存实现时启动失败。
- 签名在业务服务内校验，网关只需把签名路径加入 `chaos.gateway.whitelist`（不做 JWT 校验）直接转发。不要在网关和服务两处同时校验：
  nonce 是全局共享的，第二处会把同一请求判为重放。
- 密钥只在服务端与调用方保存，不随请求传输；通过环境变量或配置中心注入，泄露后停用该 AppKey 并重新分配。
