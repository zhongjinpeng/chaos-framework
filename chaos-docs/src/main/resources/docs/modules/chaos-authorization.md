# chaos-authorization

## 职责

OAuth2 Authorization Server，多 grant_type 登录，JWT/Redis token，互踢。源码目录为 `chaos-security/chaos-authorization`，对外 artifactId 为 `chaos-authorization`。

## 依赖方式

引入 chaos-authorization-starter。

```xml
<dependency>
    <groupId>com.chaos</groupId>
    <artifactId>chaos-authorization-starter</artifactId>
</dependency>
```

如果只扩展授权核心接口，可以直接依赖 `chaos-authorization`。

## 配置

```yaml
chaos:
  authorization:
    issuer: http://auth-server:9000
    access-token-ttl: 2h
    refresh-token-ttl: 30d
    reuse-refresh-tokens: false
    refresh-token:
      security-enabled: true
      audit-replay-enabled: true
    token:
      type: jwt
    client:
      store-type: memory
      registrations:
        chaos-client:
          secret: "{noop}chaos-secret"
          scopes:
            - read
            - write
    jwk:
      public-key-location: classpath:keys/auth-public.pem
      private-key-location: classpath:keys/auth-private.pem
      key-id: auth-key-1
      # 密钥轮换时保留的旧公钥，只用于 JWKS 发布和验签，保留到旧 token 全部过期
      previous-public-keys:
        - key-id: auth-key-0
          public-key-location: classpath:keys/auth-public-old.pem
    # 用户名密码登录失败锁定（"租户 + 用户名"与"用户名"两个维度同时计数）
    login-lock:
      enabled: true
      max-failures: 5
      lock-duration: 15m
      redis-key-prefix: chaos:authorization:login-failure
      max-local-entries: 100000
    kickout:
      enabled: false
      scope: client
      session-registry-type: auto
      redis-key-prefix: chaos:authorization:kickout
      max-local-sessions: 10000
    grant:                            # 处理器默认都注册，客户端 registrations.*.grant-types 声明后才能使用；false 可整体关闭
      default-password-enabled: true
      default-sms-enabled: true
      default-email-enabled: true
    captcha:
      enabled: false
      path: /api/v1/auth/captcha
      ttl: 2m
      length: 4
      width: 128
      height: 44
      redis-key-prefix: chaos:authorization:captcha
  production-safety:
    enabled: true
    # 发现违规项时阻止启动；迁移期可临时设为 false 只告警
    fail-fast: true
    profiles:
      - prod
      - production
```

`token.type=jwt` 使用自包含 JWT；`token.type=redis` 使用引用 token，授权信息存储在 Redis。
启用互踢后，JWT 模式会在签发新 token 前撤销旧 access token，并通过 `JwtRevocationService` 写入黑名单。
资源服务器需要开启 `chaos.security.token.jwt.revocation-check-enabled=true` 才能立即拒绝旧 JWT。

Refresh token 安全增强默认开启（跨实例防重放墓碑 + 家族吊销联动黑名单 + 实时重载用户最新权限）：

- **实时重载用户权限**：使用 `refresh_token` 换取新令牌时，授权服务器会调用 `ChaosAuthorizationUserService#loadByUserId(tenantId, userId)` 加载该用户的最新状态、角色与权限集合（账号已被禁用/锁定时直接拒绝刷新；角色权限变更在本次刷新后立即反映到新签发的 JWT / Opaque 令牌中）。**业务必须覆盖该方法**：默认实现返回空，会沿用登录时的角色权限快照，被禁用的账号也能继续刷新；未覆盖时启动会打印告警。
- **跨实例 Redis 防重放墓碑**：当 `reuse-refresh-tokens=false` 轮换时，已消费的旧 refresh token 摘要写入 Redis 墓碑（`chaos.authorization.refresh-token.redis-key-prefix=chaos:authorization:refresh-tombstone`；单机无 Redis 时回退有界内存墓碑 `max-local-tombstones=10000`）。任意实例收到已被轮换过的旧 refresh token 重放请求时，立即吊销整个令牌家族、同步将关联 access token 写入 `JwtRevocationService` 黑名单并记录 `auth.refresh.replay` 审计事件。
- **并发刷新只放行一个**：`reuse-refresh-tokens=false` 时，同一 refresh token 的并发刷新请求通过 `RefreshTokenTombstoneStore.tryClaim` 抢占（Redis key `<redis-key-prefix>:claim:<hash>`），只有一个成功，其余返回 `invalid_grant` 并记审计 `AUTH_REFRESH_REPLAY`（`refreshTokenStatus=concurrent_use`）；刷新失败时 `releaseClaim` 释放占用。自定义 `RefreshTokenTombstoneStore` 未覆盖这两个默认方法时不做并发互斥。
- **旧 access token 失效**：刷新成功后，被替换的旧 access token 写入撤销黑名单，资源服务开启 `chaos.security.token.jwt.revocation-check-enabled=true` 时立即拒绝旧 token。

JDBC 客户端、授权与授权同意存储（内置多方言建表脚本与客户端幂等种子化）：

```yaml
spring:
  datasource:
    url: jdbc:mysql://mysql.internal:3306/chaos_auth
    username: ${DB_USER}
    password: ${DB_PASSWORD}

chaos:
  authorization:
    client:
      store-type: jdbc
      # 非空时启动期按 clientId 幂等种子化写入 JDBC 客户端表（已存在则不覆盖）
      registrations:
        web-client:
          secret: "${WEB_CLIENT_BCRYPT_SECRET}"
          scopes: [read, write]
    consent:
      store-type: auto
    token:
      type: jwt
    jwk:
      store-type: redis
```

启用 `client.store-type=jdbc` 后自动装配 `JdbcRegisteredClientRepository`、`JdbcOAuth2AuthorizationService` 与 `JdbcOAuth2AuthorizationConsentService`。框架已随包提供开箱即用的多方言合并建表脚本（替代仅适配 H2 标准语法的官方原始脚本）：

- MySQL：`classpath:db/chaos-authorization-schema-mysql.sql`
- PostgreSQL：`classpath:db/chaos-authorization-schema-postgresql.sql`
- H2：`classpath:db/chaos-authorization-schema-h2.sql`

## 示例

```java
@Bean
ChaosAuthorizationUserService authorizationUserService() {
    return new ChaosAuthorizationUserService() {
        @Override
        public LoginUser authenticateByUsername(String username, String password) {
            return loadAndVerifyUser(username, password);
        }

        @Override
        public LoginUser loadByMobile(String mobile) {
            return loadUserByMobile(mobile);
        }

        @Override
        public Optional<LoginUser> loadByUserId(String tenantId, String userId) {
            // 账号禁用、锁定或不存在时抛出 AuthenticationException 拒绝刷新
            return Optional.of(loadActiveUser(tenantId, userId));
        }
    };
}

@Bean
SmsCodeVerifier smsCodeVerifier() {
    return (mobile, code) -> verifySmsCode(mobile, code);
}
```

## 多租户短信验证码与 `SmsSender` SPI

除自行实现 `SmsCodeVerifier` 外，框架内置了按“租户 + 手机号”隔离的短信验证码生成、冷却防刷、Redis 存储与核销闭环。
与 password 一样，`sms_code` 处理器与验证码服务始终注册，客户端在 grant-types 中声明 `sms_code` 即可使用（`sms.enabled` 自 4.3.0 废弃）：

```yaml
chaos:
  authorization:
    sms:
      code-length: 6
      ttl: 5m
      send-cooldown: 60s
      require-captcha: true          # 发码前强制校验图形验证码，防短信炸弹
      send-endpoint-enabled: true    # 暴露 POST /api/v1/auth/sms/send
      send-path: /api/v1/auth/sms/send
      redis-key-prefix: chaos:authorization:sms-code
```

生产模式下短信验证码启用时必须使用 Redis 存储（`RedisSmsCodeStore`，引入 `chaos-redis-starter` 后自动选用）：本地内存存储
`InMemorySmsCodeStore` 在多实例间不共享验证码与重发冷却，启动会被拒绝（放行名称 `in-memory-sms-code-store`）。

业务侧只需实现短信网关发送 SPI `SmsSender`：

```java
@Bean
SmsSender smsSender(CloudSmsClient cloudSmsClient) {
    return (tenantId, mobile, code, ttl) -> cloudSmsClient.sendVerificationCode(mobile, code, ttl);
}
```

## 邮箱验证码登录（`grant_type=email_code`，4.3.0+）

与 password 一样：`email_code` 处理器默认注册，客户端在 grant-types 中声明 `email_code` 才能使用，没有声明的项目不受影响。
与短信验证码共用同一套规则（`com.chaos.authorization.code`）：重发冷却、按 IP / 邮箱 / 全局的发码配额、只存 SHA-256 摘要、
一次性消费、Redis 存储下同一验证码核验失败 5 次即作废、登录失败锁定。邮箱去首尾空格并转小写后参与存储、冷却和锁定。

```yaml
spring:
  mail:                               # 引入 spring-boot-starter-mail 后自动使用 MailEmailSender
    host: smtp.example.com
    port: 465
    username: noreply@example.com
    password: ${SMTP_PASSWORD}        # 用环境变量注入，不写明文
    properties:
      mail.smtp.ssl.enable: true

chaos:
  authorization:
    captcha:
      enabled: true                   # email.require-captcha 默认 true，有客户端声明 email_code 而未开启图形验证码时启动失败
    email:                            # 以下都是默认值，可整段省略；发件人默认取 spring.mail.username
      code-length: 6
      ttl: 5m
      send-cooldown: 60s
      subject: 登录验证码
      text-template: 您的登录验证码是 {code}，{minutes} 分钟内有效。如非本人操作，请忽略本邮件。
    client:
      registrations:
        web:
          grant-types: [password, email_code, refresh_token]   # 声明 email_code 即可使用邮箱验证码登录
```

### 发码接口的客户端认证与按客户端配置（4.3.0+）

邮箱发码接口要求认证客户端，方式与令牌端点相同（HTTP Basic 或表单参数 `client_id` / `client_secret`），且客户端声明了 `email_code`；
短信发码接口带了客户端凭据时同样校验，不带凭据的匿名请求由 `chaos.authorization.sms.allow-anonymous-send`（默认 `true`）决定。
典型调用链是"浏览器 → 业务系统后端 → 授权服务器"：后端持有客户端密钥，并用 `user_ip` 参数传入终端用户 IP，按 IP 的配额才按用户计算。

| 响应 | 含义 |
| --- | --- |
| 401 `invalid_client` | 没有凭据（邮箱 / 关闭匿名的短信）、客户端不存在、认证方式未允许或密钥错误 |
| 403 `unauthorized_client` | 客户端没有声明 `email_code` / `sms_code` |

每个客户端可以覆盖发码配置，未配置的项使用全局值：

```yaml
chaos:
  authorization:
    client:
      registrations:
        sandbox:
          secret: ${SANDBOX_CLIENT_SECRET_HASH}
          grant-types: [password, email_code, refresh_token]
          email:
            require-captcha: false          # 示例商城后端自己做了人机校验
            from: noreply@sandbox.example.com
            subject: 【示例商城】登录验证码
            text-template: 【示例商城】您的验证码是 {code}，{minutes} 分钟内有效。
          sms:
            require-captcha: true
```

这些值写入客户端的 `ClientSettings`（键名见 `ClientCodeSettings`），随客户端保存到 Redis / JDBC 客户端仓储，运行期动态注册的客户端也可以设置。
`EmailSender.send(EmailCodeMessage)` 和 `SmsSender.send(SmsCodeMessage)` 都能拿到发码客户端 ID，自定义实现可以按客户端选择模板或短信签名。

业务在 `ChaosAuthorizationUserService` 中实现按邮箱加载用户（配置的客户端声明了 `email_code` 而没有覆盖时启动失败）：

```java
@Override
public LoginUser loadByEmail(String tenant, String email) {
    // email 已转小写；用户不存在或停用时抛出 AuthenticationException 子类（如 UsernameNotFoundException、DisabledException）
    return userRepository.findLoginUserByEmail(tenant, email)
            .orElseThrow(() -> new UsernameNotFoundException("user not found"));
}
```

调用方式：

```bash
# 1. 获取图形验证码（GET /api/v1/auth/captcha），再发送邮箱验证码
curl -X POST http://localhost:9000/api/v1/auth/email/send \
  -d 'email=alice@example.com&tenant_id=1&captcha_id=<id>&captcha_code=<答案>'
# {"sent":true,"expiresIn":300}；失败：400 invalid_email / invalid_captcha，429 rate_limited

# 2. 用验证码换取令牌
curl -u web:<secret> -X POST http://localhost:9000/oauth2/token \
  -d 'grant_type=email_code&email=alice@example.com&code=123456&tenant_id=1&scope=read'
```

- 发码不查询邮箱是否注册，未注册的邮箱同样返回 `sent=true`，接口不泄露账号是否存在；未注册邮箱登录时由 `loadByEmail` 拒绝。
- 需要 HTML 邮件或第三方邮件服务时注册自己的 `EmailSender`；完全自定义核验时注册 `EmailCodeVerifier`。
- 生产模式下邮箱验证码在用（有客户端声明 `email_code`）时，本地内存存储 `InMemoryEmailCodeStore` 会被拒绝启动，引入 `chaos-redis-starter` 后自动使用 `RedisEmailCodeStore`（key 前缀 `chaos.authorization.email.redis-key-prefix`）。

## 两步验证（4.4.0+）

```yaml
chaos:
  authorization:
    mfa:
      enabled: true
      ttl: 5m               # 第一步通过后提交验证码的有效期
      max-attempts: 5       # 一次登录最多尝试次数；另外按用户计入登录失败锁定
```

业务实现 `TotpSecretSource` 返回用户的动态口令密钥；绑定时用 `com.chaos.security.api.mfa.Totp`（`chaos-security-api`）的 `Totp.generateSecret()` 与 `Totp.provisioningUri(...)`
生成密钥和二维码内容，用 `Totp.match(...)` 确认用户输入正确后再保存。密钥等同于密码，必须加密保存，可使用同一包下的 `MfaSecretCipher`。

```text
1. grant_type=password&username=...&password=...
   400 {"error":"mfa_required","mfa_token":"...","mfa_methods":["totp"],"expires_in":300}
2. grant_type=mfa&mfa_token=...&code=123456
   200 {"access_token":"...","refresh_token":"..."}
```

- 只有绑定了第二因子的用户需要第二步。注册 `SecondFactorPolicy` Bean 可以按角色、租户强制要求，
  没有绑定时返回 `mfa_enrollment_required`，需要由管理员先完成绑定。
- `mfa` 不需要加入客户端的 `grant-types`：`mfa_token` 只能由发起第一步的客户端使用。网关若配置了
  `OAuth2GrantTypeRestriction`，需要在白名单中加入 `mfa`。
- 同一动态口令只接受一次。第二步通过后会用 `loadByUserId` 重新加载用户，期间被停用的账号不能登录。
- 恢复码、短信等其它方式：实现 `SecondFactor`，请求时用 `mfa_method` 指定。
- 状态保存在 Redis；没有 Redis 时使用进程内存储，生产环境启动时拒绝。
- 只作用于 `password`、`sms_code`、`email_code`、`external` 等本框架的登录方式，不影响标准的授权码流程。

第一步通过时写入审计动作 `auth.login.mfa_required`；只有这个动作而没有后续成功，可能说明密码已经泄露。

## 外部身份登录：LDAP、企业微信、钉钉（4.4.0+）

```yaml
chaos:
  authorization:
    client:
      registrations:
        web:
          grant-types: [password, external, refresh_token]
    external:
      providers:
        corp-ad:
          type: ldap
          tenant: acme                       # 只能登录该租户；多租户系统必须配置
          ldap:
            url: ldaps://ad.example.com
            bind-dn: cn=svc,dc=example,dc=com
            bind-password: ${LDAP_PASSWORD}
            base-dn: dc=example,dc=com
            user-filter: (sAMAccountName={0})
            subject-attribute: objectGUID    # OpenLDAP 使用默认的 entryUUID
        wecom:
          type: wecom
          client-id: ${WECOM_CORP_ID}
          client-secret: ${WECOM_SECRET}
        dingtalk:
          type: dingtalk
          client-id: ${DINGTALK_CLIENT_ID}
          client-secret: ${DINGTALK_CLIENT_SECRET}
```

| 身份源 | 请求参数（`grant_type=external`） | 稳定标识 |
| --- | --- | --- |
| LDAP / AD | `provider`、`username`、`password`；启用图形验证码时还需要 `captcha_id`、`captcha_code` | `entryUUID` / `objectGUID` |
| 企业微信 | `provider`、`code` | 企业内 `userid` |
| 钉钉 | `provider`、`code`（前端得到的 `authCode`） | `unionId` |

业务必须覆盖 `ChaosAuthorizationUserService#loadByExternalIdentity`，否则启动失败。应按“租户 + 身份源名称 + 稳定标识”
查找账号绑定，**不要用手机号、邮箱或用户名自动关联已有账号**：它们可能被重新分配，任何钉钉用户也都能完成授权。
没有绑定时抛出 `BadCredentialsException`。

- 企业微信、钉钉登录由前端发起，必须生成并核对 `state`，防止登录被替换为他人账号。
- 生产环境使用明文 `ldap://` 会拒绝启动，因为用户密码会明文传输。
- LDAP 登录计入失败锁定；身份源故障返回 `server_error`，不计入失败次数。
- 其它身份源：注册 `ExternalIdentityProvider` Bean。

## 图形验证码

开启后，框架通过 JDK AWT 在后端生成 PNG 图片，并使用 Redis 保存带 TTL 的答案摘要：

```yaml
chaos:
  authorization:
    captcha:
      enabled: true
```

验证码接口默认为 `GET /api/v1/auth/captcha`，返回 `captchaId`、PNG `imageData` 和
`expiresIn`。业务服务需将该路径加入匿名访问白名单。password grant 同时提交
`captcha_id` 与 `captcha_code`；验证码在首次校验时原子删除，输入错误也必须重新获取，
refresh token grant 不受影响。

```bash
curl http://auth-server:9000/api/v1/auth/captcha

curl -u chaos-client:chaos-secret \
  -d 'grant_type=password&username=admin&password=123456&captcha_id=...&captcha_code=ABCD' \
  http://auth-server:9000/oauth2/token
```

应用可覆盖 `CaptchaImageGenerator`、`CaptchaStore` 或 `CaptchaService` Bean，替换图片算法、
存储和风控策略。验证码原文和答案摘要均不得进入访问日志或审计属性。

自定义 grantType：

```java
@Bean
ChaosGrantAuthenticationHandler socialGrantHandler() {
    return new ChaosGrantAuthenticationHandler() {
        @Override
        public AuthorizationGrantType grantType() {
            return new AuthorizationGrantType("social");
        }

        @Override
        public LoginUser authenticate(Map<String, Object> parameters) {
            return loadSocialUser((String) parameters.get("provider"), (String) parameters.get("openId"));
        }
    };
}
```

Redis token 和互踢：

```yaml
chaos:
  authorization:
    token:
      type: redis
      redis-key-prefix: chaos:authorization
    kickout:
      enabled: true
      scope: global
```

JWT token 和跨实例互踢：

```yaml
spring:
  data:
    redis:
      host: redis.internal
      port: 6379

chaos:
  authorization:
    token:
      type: jwt
    kickout:
      enabled: true
      scope: client
      session-registry-type: redis
      redis-key-prefix: chaos:authorization:kickout
```

资源服务器配置：

```yaml
spring:
  security:
    oauth2:
      resourceserver:
        jwt:
          jwk-set-uri: http://auth-server:9000/oauth2/jwks

chaos:
  security:
    token:
      jwt:
        revocation-check-enabled: true
```

互踢范围：

```text
client：同一用户在同一个 OAuth2 client 下只保留最新登录。
device：同一用户在同一个 OAuth2 client 和同一设备下只保留最新登录；未传 device_id 时降级为 client。
global：同一用户所有 OAuth2 client 只保留最新登录。
```

授权会话索引：

```text
auto：存在 RedisTemplate 时使用 Redis，否则使用本地内存。
memory：本地内存索引，仅适合单实例开发和测试。
redis：Redis 索引，适合生产多实例授权服务器。
```

JWT 互踢索引会保存授权 ID、用户、客户端、设备 ID、IP、User-Agent、grant_type、access token 撤销标识和过期时间。
旧授权对象已过期或不在当前实例内存中时，授权中心仍会按索引中的 token 标识写入黑名单并清理索引。

## 生产安全检查

授权服务器默认启用生产安全检查。命中 `prod`、`production` 或 `prd` profile（与全局 `chaos.production-safety.profiles` 默认值一致；或 `production-mode=true`）时，
如果仍使用本地开发默认值，**默认阻止应用启动**（`production-safety.fail-fast=true`）。这些默认值上线后分别意味着
公开的客户端凭据、每次重启全员掉线、注销和互踢不生效，不能只停留在 WARN 日志里：

```text
issuer 使用 localhost/127.0.0.1
client.secret 使用 {noop} 明文密钥
实际装配 InMemoryRegisteredClientRepository
实际装配 InMemoryOAuth2AuthorizationService 或 InMemoryOAuth2AuthorizationConsentService
实际装配 NoopJwtRevocationService
实际未装配 AuditEventPublisher 或装配 NoopAuditEventPublisher
启用 kickout 后仍使用 InMemoryAuthorizationSessionRegistry 或 NoopAuthorizationKickoutService
未配置固定 public/private JWK，依赖启动期临时生成密钥
启用短信验证码后仍使用 InMemorySmsCodeStore（放行名称 in-memory-sms-code-store）
启用邮箱验证码后仍使用 InMemoryEmailCodeStore（放行名称 in-memory-email-code-store）
```

以下两项只输出告警，不阻止启动（重启丢失动态注册客户端，但不影响已配置客户端签发 token）：

```text
client.store-type 使用 memory / 实际装配 InMemoryRegisteredClientRepository
实际装配 InMemoryOAuth2AuthorizationConsentService
```

生产推荐配置：

```yaml
spring:
  profiles:
    active: prod

chaos:
  authorization:
    issuer: https://auth.example.com
    client:
      store-type: jdbc
    jwk:
      public-key-location: /etc/chaos/keys/auth-public.pem
      private-key-location: /etc/chaos/keys/auth-private.pem
      key-id: auth-key-2026-01
```

如果企业使用 `prd`、`online` 等非标准生产 profile，需要显式配置：

```yaml
chaos:
  production-safety:
    profiles:
      - prd
      - online
```

违规项默认阻止启动。不建议长期放宽 `allow-*` 开关，也不建议长期设置 `fail-fast=false`。
若必须分阶段上线，可只临时放宽对应项，例如 `allow-memory-authorization-store=true` 或
`allow-noop-jwt-revocation-service=true`；替换为 JDBC、Redis、真实审计发布器后应删除放行配置。

## 退出登录

`POST /api/v1/auth/logout`（路径由 `chaos.authorization.logout.path` 配置）携带 `Authorization: Bearer <access_token>`，
并以表单参数 `refresh_token` 提交 refresh token（`application/x-www-form-urlencoded`，不要放在 URL 上）：

```bash
curl -X POST http://auth-server:9000/api/v1/auth/logout \
  -H "Authorization: Bearer ${access_token}" \
  -d refresh_token="${refresh_token}"
```

只提交 access token 时，如果它已经过期，授权存储可能查不到对应会话，接口返回 `{"revoked": false}`，refresh token 仍然有效。
两个 token 任一有效即可结束会话。框架依次执行：

1. 通过 `JwtRevocationService` 把 access token 写入撤销黑名单（TTL 为 token 剩余有效期）；
2. 从互踢会话索引中移除该授权；
3. 从 `OAuth2AuthorizationService` 删除授权记录；
4. 发布 `auth.token.revoke` 审计事件。

JWT 自包含 token 在资源服务器本地验签，只删除授权记录不会让 token 失效，因此资源服务器必须开启
`chaos.security.token.jwt.revocation-check-enabled=true` 并与授权服务器共享同一份 Redis 黑名单。

## 登录失败锁定

默认用户名密码 grant 同时按"租户 + 用户名"（key `t:<tenant>:<user>`）与"用户名"（key `a:<user>`）两个维度统计连续认证失败次数，用户名忽略大小写，任一维度达到阈值即锁定；租户来自客户端参数，只按租户计数时攻击者每次换一个租户值就能绕过锁定。3.0.0 起两类 key 使用不同前缀（此前 `tenant_id=*` 时两类 key 重合，一次失败计两次），**升级后现有失败计数与锁定状态重置**：

- 达到 `login-lock.max-failures` 后，在 `lock-duration` 内直接返回 `invalid_grant`（`too many failed login attempts`），不再调用业务身份服务；
- 登录成功清零计数；
- 存在 `StringRedisTemplate` 时使用 `RedisLoginFailureLimiter`（Lua 原子自增 + 过期），集群共享计数；否则使用单实例内存实现；
- 注册自定义 `LoginFailureLimiter` Bean 可接入风控平台；设置 `login-lock.enabled=false` 可关闭；
- 按客户端 IP 的暴力破解防护见下一节"认证端点配额"；网关 `chaos.gateway.rate-limit` 仍可在更外层叠加限流。

## 认证端点配额

授权服务器对公开认证端点内置按客户端 IP、手机号与全局维度的配额（`chaos.authorization.rate-limit.*`，默认启用）：

| 端点 | 维度与默认值 | 超限响应 |
| --- | --- | --- |
| 短信发码 `POST /api/v1/auth/sms/send` | 每 IP 10 次/分钟、每手机号 10 次/小时、全局 1000 条/分钟 | `429`，`{"sent":false,"error":"rate_limited"}`，`Retry-After: 60` |
| 邮箱发码 `POST /api/v1/auth/email/send` | 每 IP 10 次/分钟、每邮箱 10 次/小时、全局 1000 封/分钟 | 同短信发码 |
| token 端点 `grant_type=password` / `sms_code` / `email_code` | 每 IP 60 次/分钟；全局默认关闭 | `429`，OAuth2 错误体 `{"error":"rate_limited",...}`，`Retry-After` 为 IP 窗口秒数 |
| 图形验证码 `GET /api/v1/auth/captcha` | 每 IP 30 次/分钟；全局默认关闭 | `429`，无响应体 |

```yaml
chaos:
  authorization:
    rate-limit:
      enabled: true
      fail-open: true                   # 限流后端（Redis）故障时放行并告警
      sms-send:
        per-ip: 10/1m
        per-mobile: 10/1h
        global: 1000/1m
      email-send:
        per-ip: 10/1m
        per-email: 10/1h
        global: 1000/1m
      login:
        grant-types: [password, sms_code, email_code]
        per-ip: 60/1m
        global: 0
      captcha:
        per-ip: 30/1m
  web:
    forwarding:
      trusted-proxies: [10.0.0.0/8]       # 部署在负载均衡/网关后必须配置，否则所有请求的 IP 都是代理地址
```

- 客户端 IP 与登录审计使用同一套可信代理解析（`chaos.web.forwarding.trusted-proxies`，与业务服务、网关共用同一个键），不信任客户端自报的 `X-Forwarded-For`；**部署在代理后却未配置可信代理时，按 IP 的配额会退化为全站共享配额**。
- 手机号与全局配额在图形验证码和重发冷却通过之后才占用，未通过人机校验的请求无法耗尽他人号码或全站配额；全局登录配额本身可被攻击者耗尽，默认关闭。
- 计数后端：容器中已有非内存 `RateLimiter` Bean（如 `chaos-redis-starter` 的 Redisson 集群限流）时直接复用；否则存在 `StringRedisTemplate` 时使用 `RedisAuthorizationRateLimiter`（Lua 滑动窗口，key 前缀 `rate-limit.redis-key-prefix`）；都没有时退化为单实例内存计数，生产模式下授权服务器生产安全检查会告警。
- 任一维度 `limit <= 0` 即关闭该维度，`rate-limit.enabled=false` 整体关闭；注册自定义 `AuthorizationRateLimiter` Bean 可完全接管。

## JWK 密钥轮换（本地 PEM 双公钥过渡与 `RedisJwkSource` 集群热轮换）

授权中心支持两种生产级 JWK 签名密钥管理与零停机轮换模式：

### 方式一：`RedisJwkSource` 多实例共享热轮换（CLI 生产模板默认）

配置 `chaos.authorization.jwk.store-type: redis` 后，集群所有节点共享 Redis 键 `chaos:authorization:jwk:set` 中的 JWKSet（本地按 `cache-ttl: 1m` 短期缓存）：

```yaml
chaos:
  authorization:
    token:
      type: jwt
    jwk:
      store-type: redis
      redis-key: chaos:authorization:jwk:set
      cache-ttl: 1m
```

- 首次启动若 Redis 中尚无密钥，由首个抢占初始化锁的节点自动生成持久化 RSA 密钥对写入 Redis，其余节点直接复用，彻底避免多副本密钥不一致或滚动重启全员掉线；
- 在线轮换（`RedisJwkSource#rotate`）分两阶段：新签名密钥立即写入 Redis JWKSet 并通过 `/oauth2/jwks` 发布，**只用于验签**；
  经过 `chaos.authorization.jwk.rotation-activation-delay`（默认 `cache-ttl + 30s`）后才用于签发，到期前仍用原密钥签名。
  启用时间保存在 JWKSet 中，各实例按本地时钟判定，不依赖缓存刷新。新密钥启用后，旧密钥的私钥被移除、降级为仅验签的公钥，
  保留到旧 token 全部过期。延迟必须覆盖其他实例的本地 JWK 缓存（`cache-ttl`）与资源服务对未知 `kid` 的 JWKS 拉取节流（30 秒），
  调得过小会让新 token 在资源服务拿到新公钥前被判为签名无效。执行轮换前，所有授权服务器实例必须已升级到 3.0.0：
  旧版本实例只按"带私钥"挑选签名密钥，遇到两把带私钥的密钥会签发失败。
- **生产环境务必配置加密密钥** `chaos.authorization.jwk.redis-encryption-key`（`openssl rand -base64 32`，所有节点相同，建议通过环境变量
  `CHAOS_AUTHORIZATION_JWK_REDIS_ENCRYPTION_KEY` 注入）：JWKSet 含签名私钥，配置后以 AES-256-GCM 密文（`chaos-jwk-enc:v1:` 前缀）写入 Redis，
  未配置时保持明文存储（兼容旧版本），启动诊断给出 WARN；能读取 Redis 的人即可伪造任意 token。
- **已有明文 JWKSet 默认不迁移**：配置密钥后新实例能读明文和密文，但写回时保持 Redis 里原有的格式（密钥轮换也一样），
  只有从零新建的 JWKSet 直接加密。因为旧实例读不了密文，自动迁移会让滚动升级期间的旧实例签发 token 失败。迁移分两步：
  1. 所有实例升级，并配置相同的 `chaos.authorization.jwk.redis-encryption-key`；此时 Redis 中仍是明文。
  2. 全部实例完成升级后，设置 `chaos.authorization.jwk.redis-encryption-migrate=true` 并滚动重启；下一次加载或轮换时以 CAS 改写为密文。

### 方式二：本地 PEM 文件 + `previous-public-keys` 滚动轮换

1. 生成新密钥，把当前 `public-key-location` 移到 `previous-public-keys`，并保留原 `key-id`；
2. `public-key-location`/`private-key-location`/`key-id` 指向新密钥并发布；
3. 新 token 使用新密钥签发，JWKS 端点同时发布新旧公钥，旧 token 继续可验签；
4. 至少等待一个 `access-token-ttl`（使用 refresh token 轮换时等待 refresh token 全部轮换完）后删除旧公钥。

签发时只会选择带私钥的当前密钥，旧公钥不会参与签名。

## 活跃会话查询与强制下线运维端点（`chaosAuthSessions`）

登录审计与会话索引中的 `ip` 由服务端推导，客户端表单参数 `ip` / `user_agent` 不会生效：直连对端命中
`chaos.web.forwarding.trusted-proxies`（未配置时沿用 `chaos.web.forwarding.trusted-proxies`）时才从 `X-Forwarded-For` / `X-Real-IP`
解析客户端 IP，否则取直连地址。部署在网关、Ingress 之后时请配置代理网段，例如 `trusted-proxies: [10.0.0.0/8]`。
互踢在新 token 签发并保存成功之后执行，签发失败不会影响用户原有会话。

授权会话索引包含 `tenantId`、`principalName`、`registeredClientId`、`deviceId`、`ip`、`userAgent`、`grantType` 与 `accessTokenId` 摘要。除编程式注入 `AuthorizationSessionOperations` 执行按单条授权、用户或整租户踢人外，还可在内部管理端口按需启用 Actuator 端点：

```yaml
management:
  server:
    port: 9090
  endpoints:
    web:
      exposure:
        include: health,info,prometheus,chaosAuthSessions

chaos:
  authorization:
    session-endpoint:
      enabled: true   # 默认 false
```

- `GET http://127.0.0.1:9090/actuator/chaosAuthSessions?tenantId=tenant-a&userId=10001&limit=50`：查询脱敏活跃会话摘要（单次上限 500 条，不暴露任何 token 原文）；
- `DELETE http://127.0.0.1:9090/actuator/chaosAuthSessions?tenantId=tenant-a&userId=10001`（或传 `authorizationId` / 仅传 `tenantId`）：批量撤销授权记录并同步写入 Redis JWT 黑名单。

设备级互踢请求示例：

```bash
curl -u chaos-client:chaos-secret \
  -H 'X-Device-Id: web-chrome-001' \
  -H 'X-Forwarded-For: 10.0.0.10' \
  -d 'grant_type=password&username=admin&password=123456&scope=read write' \
  http://auth-server:9000/oauth2/token
```

也可以通过表单参数传递设备 ID：

```bash
curl -u chaos-client:chaos-secret \
  -d 'grant_type=sms_code&mobile=13800000000&code=123456&device_id=ios-001&scope=read' \
  http://auth-server:9000/oauth2/token
```

设备 ID 会进入授权会话索引、互踢审计和 JWT `deviceId` claim。禁止传递密码、验证码、完整 token 等敏感值作为设备 ID 或扩展参数。

标准撤销端点：

```bash
curl -X POST http://auth-server:9000/oauth2/revoke \
  -u chaos-client:chaos-secret \
  -d token="${access_token}"
```

`/oauth2/revoke` 会保留 Spring Authorization Server 官方客户端校验和授权失效逻辑，并额外把 access token 写入 `JwtRevocationService` 黑名单。
只撤销 access token 时 refresh token 仍然有效，会话继续出现在在线列表中，也能被强制下线；要结束会话请撤销 refresh token。

Refresh token 重放嫌疑会记录审计事件：

```text
auth.refresh.replay
```

Refresh token 刷新成功会记录审计事件：

```text
auth.refresh.success
```

## 授权码流程、OIDC 与单点登录（4.4.0+）

标准的 `authorization_code + PKCE`、发现文档、JWKS、`/connect/logout` 由 Spring Authorization Server 提供。框架在此之上补了下面几件事。
所有开关默认关闭，不配置时过滤器链与之前相同；`password`、`email_code`、`sms_code`、`external`、`mfa`、`refresh_token` 不受影响。

```yaml
chaos:
  authorization:
    login-page: /login                    # 未登录访问 /oauth2/authorize 时带到这里
    login-page-return-parameter: return_to
    consent-page: /consent                # 自定义确认页，不配则用自带页面
    authorization-code:
      kickout-enabled: false              # 授权码换出令牌后是否参与互踢
    introspection:
      required-scope: introspect          # 只有带该作用域的客户端能调用 /oauth2/introspect
    oidc:
      user-info-enabled: true             # 让 /userinfo 可用
      back-channel-logout:
        enabled: true
        request-timeout: 5s
        logout-token-ttl: 2m
        revoke-authorizations: false
    rate-limit:
      user-ip-trusted-clients: [bff]      # 这些客户端可以用 user_ip 代终端用户上报 IP
```

### 授权码换出的令牌与会话索引

用授权码换出的令牌与其他登录方式一样登记到会话索引并写登录审计（`auth.login.success`，`grantType=authorization_code`；
授权码无效、已使用时写 `auth.login.failure`），按用户或租户强制下线能撤销到它们。登记失败时本次换令牌失败并撤回刚签发的授权。
这一项没有开关。默认不参与互踢：单点登录下同一个用户会依次登录多个应用，需要互踢时设置 `authorization-code.kickout-enabled=true`，
并确认 `kickout.scope` 不会让这些应用互相踢下线。

### 接入统一登录会话：`AuthorizationEndpointPrincipalResolver`

授权端点需要知道浏览器是谁。注册一个 `AuthorizationEndpointPrincipalResolver` Bean，把业务系统自己的登录状态（通常是一个 HttpOnly Cookie
对应的统一登录会话）交给框架：

```java
@Component
class SsoPrincipalResolver implements AuthorizationEndpointPrincipalResolver {

    @Override
    public Optional<AuthorizationEndpointPrincipal> resolve(HttpServletRequest request, Endpoint endpoint) {
        return sessions.current(cookies.read(request))
                .flatMap(session -> endpoint == Endpoint.LOGOUT
                        ? Optional.of(identityOnly(session))
                        : reload(session, request.getParameter("client_id")))
                .map(found -> new AuthorizationEndpointPrincipal(found.user(), found.publicId(), found.loginAt()));
    }

    @Override
    public void onLogout(HttpServletRequest request, HttpServletResponse response, OidcLogoutAuthenticationToken logout) {
        sessions.close(cookies.read(request));
        response.addHeader(HttpHeaders.SET_COOKIE, cookies.expire());
    }
}
```

- 框架在 `/oauth2/authorize` 与 `/connect/logout` 之前调用 `resolve`。返回登录身份时本次请求按该用户已登录处理，身份只在本次请求内有效，
  不写入 HTTP 会话，也不依赖过滤器链使用哪种 `SecurityContextRepository`。返回空或抛出异常按未登录处理。
- 每次授权都应在 `resolve` 里重新加载用户：账号停用、租户到期、不允许访问 `client_id` 指向的应用时返回空。
- `onLogout` 在登出请求通过校验（`id_token_hint` 等）之后、重定向之前调用，伪造的登出链接走不到这里。
- `AuthorizationEndpointPrincipal.sessionId` 会写进 `id_token` 的 `sid`，接入的应用看得到，不能是 Cookie 里的会话凭据本身，
  请使用它的摘要或另行生成的标识；`authenticatedAt` 写进 `auth_time`。两者可以为空。

未登录的浏览器访问授权端点时：配置了 `login-page` 就带到 `<login-page>?return_to=<原授权地址>`，回跳地址只含本服务内的路径与查询串；
带 `prompt=none` 的请求不跳转，由授权端点按协议返回 `login_required`。登录页是本站路径（以 `/` 开头）时自动加入默认过滤器链的放行名单，
登录页必须自己检查 `return_to` 只指向授权端点。

### `/userinfo`

`oidc.user-info-enabled=true` 后，`/userinfo` 接受授权服务器自己签发的访问令牌（JWT 与不透明令牌都直接查授权存储，已撤销的令牌立即失效），
要求令牌带 `openid` 范围。默认返回 `sub`、`tenantId`（与访问令牌的 claim 同名），带 `profile` 范围时加 `preferred_username`。角色、权限、姓名、邮箱等由应用注册
`OidcUserInfoClaimsCustomizer` Bean 按授权范围补充。Bearer 令牌只在 `/userinfo` 上读取，其余端点仍按客户端凭据认证。

### `id_token` 的 `sid` / `auth_time` 与后端通道登出

经统一登录会话签发的 `id_token` 带 `sid`、`auth_time` 与 `tenantId`，刷新后重新签发的 `id_token` 保持同一个 `sid`。

`oidc.back-channel-logout.enabled=true` 后注册 `OidcBackChannelLogoutService`，发现文档增加 `backchannel_logout_supported` 与
`backchannel_logout_session_supported`。统一登录会话结束时，向在该会话下登录过、且登记了通知地址的客户端各发一个签名的 `logout_token`
（表单 POST，`typ=logout+jwt`，与 `id_token` 用同一组签名密钥）：

- 通知地址写在客户端的 `ClientSettings` 里，键为 `ClientOidcSettings.BACKCHANNEL_LOGOUT_URI`（`settings.chaos.oidc.backchannel-logout-uri`）。
  必须是 https，本机回环地址可以用 http；不跟随重定向。
- `/connect/logout` 接受登出请求时框架自动通知。统一登录会话因其他原因结束（用户在登录页登出、管理员强制下线、改密）时，
  由业务系统调用 `OidcBackChannelLogoutService.logoutSession(tenantId, userId, sid)`；`sid` 传空表示通知该用户登录过的全部应用。
- 通知异步发出，不等待应用响应，应用不可达只记录日志、不重试。`revoke-authorizations=true` 时同时撤销这些应用在该会话下拿到的令牌；
  默认不撤销，由应用收到通知后结束自己的会话。
- 依赖会话索引：`kickout.session-registry-type` 不能是关闭状态，多实例部署使用 Redis 索引。

### 内省端点按作用域限制

内省结果里有用户、租户、角色与权限，而内省端点默认只要求客户端通过认证。设置 `introspection.required-scope` 后，只有登记了该作用域的客户端
能调用 `/oauth2/introspect`，其余客户端得到 `403 insufficient_scope`。属性为空（默认）时不限制。配置后记得给网关、资源服务器使用的客户端
加上这个作用域，否则它们的不透明令牌校验会全部失败。

### 令牌端点的 `user_ip`

业务系统后端代用户调用令牌端点时，服务端解析出的 IP 是后端的地址，所有用户共用同一份按 IP 的登录配额。把后端使用的客户端 ID 加入
`rate-limit.user-ip-trusted-clients` 后，它传入的 `user_ip` 参数会作为登录 IP，用于登录配额、会话索引、审计，以及传给
`ChaosGrantAuthenticationHandler` 的 `ip` 参数；名单外的客户端传入时忽略，格式不是 IP 字面量时也忽略。发码接口的 `user_ip` 不受该名单影响。

### 刷新时的会话信息与不开启会话的登录方式

- 首次签发令牌时授权对象上记录会话起始时间，刷新后保留。需要按会话做判断（例如会话最长时长）的 `ChaosAuthorizationUserService`
  覆盖 `loadByUserId(tenantId, userId, authorization)`，用 `AuthorizationSessionAttributes.sessionStartedAt(authorization)` 读取；
  要拒绝刷新时抛出 `AuthenticationException`。升级前签发的授权没有这个值，返回空，由实现方决定如何处理。
  经统一登录会话签发的授权，起始时间取 `auth_time`，而不是换令牌的时间。
- `ChaosGrantAuthenticationHandler.createsSession()` 返回 `false` 的登录方式（例如用个人访问令牌换访问令牌）签发令牌时不触发互踢；
  签发的令牌仍登记到会话索引，按用户强制下线时一并撤销。

## 扩展点

- 优先注册 Spring Bean 覆盖默认实现。
- 不在业务代码中依赖 autoconfigure 类。
- 不跨层调用 infra 实现，domain/application 只依赖接口。
- `client.store-type=jdbc` 可接入官方 JDBC 客户端和授权存储；覆盖 `RegisteredClientRepository` 可接入自研客户端中心。
- 覆盖 `SmsCodeVerifier` 可接入短信平台、图形验证码或风控校验。
- 注册 `EmailSender` 可替换默认 SMTP 投递（HTML 模板、第三方邮件服务）；覆盖 `EmailCodeVerifier` 可完全接管邮箱验证码核验。
- 覆盖 `AuthorizationSessionRegistry` 可接入自研会话中心。
- 注册 `AuthorizationEndpointPrincipalResolver` 把统一登录会话接到授权端点与 OIDC 登出端点；注册 `OidcUserInfoClaimsCustomizer`
  调整 `/userinfo` 的返回内容。
- 覆盖 `JwtRevocationService` 可接入外部黑名单、网关会话中心或 introspection。

## 注意事项

- 生产环境必须配置固定 RSA PEM 密钥；未配置时自动生成临时密钥，只适合本地开发，生产 profile 下会阻止启动。
- `ChaosAuthorizationAutoConfiguration` 显式先于 `ChaosSecurityAutoConfiguration` 与 Spring Boot 默认安全自动装配执行，授权服务器端点过滤器链稳定优先注册。
- JWT 模式下已签发 access token 是自包含 token；需要立即失效时，授权服务器和资源服务器必须共享同一套 `JwtRevocationService` 存储。
- 生产环境建议保持 `reuse-refresh-tokens=false`，让 refresh token 每次使用后轮换。
- 生产多实例授权服务器建议设置 `kickout.session-registry-type=redis`。
- 本地内存授权会话索引默认最多保留 `10000` 个会话，超过后拒绝记录新会话，避免高基数登录无限占用内存。
- 自定义 grantType 时，客户端 `RegisteredClient` 也必须声明允许对应 grantType。
- JDBC 模式不会自动初始化表结构，建议使用 Flyway/Liquibase 管理官方 schema。
- 需要多端同时在线时建议使用 `kickout.scope=device`，由前端、App 或设备管理服务稳定生成 `device_id`。
