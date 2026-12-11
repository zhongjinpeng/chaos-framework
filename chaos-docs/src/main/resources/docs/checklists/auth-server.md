# 生产检查清单：OAuth2 授权服务器

适用于 `chaos-authorization-starter`（或 `chaos-archetype-auth-server` 生成的项目）。标注 **[启动拦截]** 的条目缺失时，
授权服务器生产安全检查会阻断启动，报错会逐项列出违规内容；其余条目需要人工确认。

配置参考：[templates/auth-server/application-prod.yml](../templates/auth-server/application-prod.yml)。

## 1. 身份适配

- [ ] 已实现 `ChaosAuthorizationUserService` 对接用户中心（密码策略、账号状态、租户、角色与权限；并覆盖 `loadByUserId`，否则刷新令牌时不会重载角色权限，也不会拒绝已禁用账号）。
- [ ] archetype 生成的 `DevIdentityConfiguration`（演示账号）已删除；它在 `prod`/`production`/`prd` profile 下不会加载，
      未提供实现时框架默认拒绝所有登录。
- [ ] 只有需要的客户端在 `grant-types` 中声明了 `sms_code` / `email_code`（处理器默认注册，客户端声明即可使用）。
- [ ] 启用短信登录时已注册 `SmsSender` Bean（发码接口需要；`chaos.authorization.sms.require-captcha=true` 防短信炸弹）且有 Redis 存储，或自定义 `SmsCodeVerifier`。
- [ ] 启用邮箱验证码登录时已开启图形验证码与 Redis 存储，`spring.mail.password` 通过环境变量注入，`ChaosAuthorizationUserService` 已覆盖 `loadByEmail`，需要的客户端已加 `email_code` 授权类型。

## 2. 生产模式识别

- [ ] 以 `prod`、`production` 或 `prd` profile 启动（与全局 `chaos.production-safety.profiles` 默认值一致）。
- [ ] 没有设置 `chaos.production-safety.fail-fast=false` 或任何 `allow-*` 放行开关。

## 3. 签发配置

- [ ] **[启动拦截]** `chaos.authorization.issuer` 为对外可访问地址，不是 localhost，且与网关 / 业务服务配置的 issuer 一致。
- [ ] **[启动拦截]** 客户端密钥不是 `{noop}` 明文，使用 `{bcrypt}` 等格式并从 Secret 注入。
- [ ] **[启动拦截]** 配置持久化 JWK 签名密钥：推荐多实例集群开启 `chaos.authorization.jwk.store-type=redis`（`RedisJwkSource` 共享密钥集与在线热轮换，CLI 生产模板默认），或配置固定 PEM（`jwk.key-id`、`private-key-location`、`public-key-location`，轮换时把旧公钥放入 `jwk.previous-public-keys`）。
- [ ] token 有效期（`access-token-ttl`、`refresh-token-ttl`）已按安全要求评估，保持 `reuse-refresh-tokens=false` 与 `refresh-token.security-enabled=true`（Redis 跨实例重放墓碑检测并联动吊销整个令牌家族）。

## 4. 存储与撤销

- [ ] **[启动拦截]** 客户端与授权记录使用持久化存储：CLI 默认生产体制采用 `token.type=jwt` + `client.store-type=jdbc`（先执行多方言脚本 `classpath:db/chaos-authorization-schema-{mysql,postgresql,h2}.sql`）；集中式引用令牌备选方案采用 `token.type=redis` + `client.store-type=redis`（见 `templates/auth-server/application-prod.yml`）。
- [ ] **[启动拦截]** token 黑名单为 Redis 实现（`RedisJwtRevocationService`），不是 `NoopJwtRevocationService`；资源服务 / 网关与授权服务器共用同一 Redis 黑名单 key。
- [ ] **[启动拦截]** 启用踢人下线时，会话注册表为 Redis 实现。
- [ ] **[启动拦截]** 提供有效的审计发布器（接入 `spring-boot-starter-jdbc` 并执行 `db/chaos-audit-schema-{mysql,postgresql,h2}.sql`、开启 `chaos.audit.jdbc.enabled=true` + `chaos.audit.async.enabled=true`）。

## 5. 暴力破解防护

- [ ] `chaos.authorization.login-lock` 保持启用，`max-failures` / `lock-duration` 已评估。
- [ ] 已评估 `chaos.authorization.rate-limit.*` 认证端点配额（短信 / 邮箱发码、password / sms_code / email_code 登录、图形验证码），部署在代理后已配置 `chaos.web.forwarding.trusted-proxies`，且存在 Redis 共享计数。
- [ ] 网关对 `/oauth2/token`、`/api/v1/auth/sms/send` 及 `/api/v1/auth/email/send` 限流（不要把它们加入 `rate-limit.skip-paths`）。

## 6. 独立管理端口与可观测性验证

- [ ] 生产环境已配置独立内部管理端口 `management.server.port: 9090`（不经外部 Ingress 暴露），K8s 探针与 Prometheus `ServiceMonitor` 均抓取内部 `9090` 端口；主业务端口 `9000` 仅开放 OAuth2 协议端点与 `/actuator/health/**`（若按需开启 `chaos.authorization.session-endpoint.enabled=true` 暴露 `/actuator/chaosAuthSessions`，严禁暴露到公网端口）。
- [ ] 启动报告无 WARN 诊断；验证登录 → 访问业务接口 → 注销 / 重复使用旧 Refresh Token 重放 → 关联 token 立即全部失效；连续输错密码触发锁定。

参考：[chaos-authorization](../modules/chaos-authorization.md) · [启动诊断](../diagnostics.md) · [配置参考](../configuration-reference.md)
