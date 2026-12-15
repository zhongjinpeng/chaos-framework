# 生产检查清单：API 网关

适用于 `chaos-gateway-starter`（或 `chaos-archetype-gateway` 生成的项目）。标注 **[启动拦截]** 的条目缺失时，
启动会被阻断并给出修复方法；其余条目需要人工确认。

配置参考：[templates/gateway/application-prod.yml](../templates/gateway/application-prod.yml)。

## 1. 依赖

- [ ] **[启动拦截]** 已引入 `chaos-redis-starter`：多实例必须使用 Redis 集群限流，`InMemoryRateLimiter` 在生产 profile 下不允许使用。
- [ ] 没有引入 `chaos-web-starter` / `chaos-web-service-starter`（Servlet）。
- [ ] 使用 Nacos 动态路由时引入 `chaos-cloud-nacos-starter` 并配置 `chaos.gateway.nacos-routes.enabled=true`。

## 2. 生产模式识别

- [ ] 以 `prod`、`production` 或 `prd` profile 启动；没有设置 `chaos.production-safety.fail-fast=false`。

## 3. 鉴权

- [ ] `chaos.security.enabled=true`（默认）。
- [ ] JWT 模式（CLI 默认生产体制）：已配置 `spring.security.oauth2.resourceserver.jwt.jwk-set-uri`、`spring.security.oauth2.resourceserver.jwt.issuer-uri` 与 `audiences`，且接入共享 Redis JWT 黑名单（缺失 **[启动拦截]**，防止同一 JWKS 签发给其他受众的 token 越权通过或注销/互踢失效）。
- [ ] opaque 模式（集中式引用令牌备选）：`spring.security.oauth2.resourceserver.opaquetoken.introspection-uri`、`spring.security.oauth2.resourceserver.opaquetoken.client-id` 与 `spring.security.oauth2.resourceserver.opaquetoken.client-secret` 已配置（缺失 **[启动拦截]**），评估 `cache-ttl`（撤销生效的最大延迟）与 `timeout`。
- [ ] 代理前端登录路由（`OAuth2ClientAuthentication`）仅开放必要的 `chaos.gateway.oauth2-clients.<name>.allowed-grant-types`（默认不含 `client_credentials`）。
- [ ] `chaos.gateway.whitelist` 只包含真正公开的路径（默认仅 `/actuator/health/**`）；登录、验证码等接口虽然在白名单中，仍参与限流。

## 4. 网络、灰度与代理

- [ ] `chaos.web.forwarding.trusted-proxies` 配置为 SLB / Ingress 地址段，否则黑名单、按 IP 限流看到的都是代理 IP（未配置时启动报告会提示）。
- [ ] 保持 `chaos.gateway.reject-ambiguous-path=true`，确认业务 URL 不依赖 `..`、`;`、`%2f`；开启粗粒度鉴权（`chaos.gateway.access.enabled=true`）且存在访问规则时，歧义路径直接拒绝。
- [ ] `chaos.gateway.internal-headers` 包含所有下游信任的内部身份与治理头（默认 `X-User-Id`、`X-Tenant-Id`、`X-Gray-Tag`），且保持 `chaos.gateway.gray.allow-external-gray-tag=false` 剥离外部伪造灰度头。

## 5. 限流、舱壁与租户

- [ ] `chaos.gateway.rate-limit.default-permits-per-second` 已按容量评估；SSE / WebSocket 长连接已自动豁免并发信号量舱壁。
- [ ] `rate-limit.skip-paths` 只跳过健康检查等无成本路径。
- [ ] 明确 `rate-limit.fail-open` 取舍（Redis 故障时放行或拒绝），并为 Redis 与 `chaos.ratelimit.errors` 配置告警。
- [ ] 多租户：保持 `chaos.gateway.tenant.fail-closed=true` 与 `allow-authenticated-tenant-selection=false`（无租户 claim 的已认证 token 携带 `X-Tenant-Id` 默认返回 403；平台管理员切租户须确认下游有权限核验后再开启）。

## 6. Redis

- [ ] `chaos.redis.key-prefix` 已设置，避免与业务服务共用 Redis 时限流 key 冲突（JWT 黑名单不受前缀影响，跨服务共享）。

## 7. 独立管理端口与可观测性验证

- [ ] 生产环境已配置独立内部管理端口 `management.server.port: 9090`（不经外部 Ingress 暴露），K8s 三态探针与 Prometheus `ServiceMonitor` 均抓取内部 `9090` 端口；主业务端口 `8080` 不暴露 `/actuator/prometheus`。
- [ ] 启动报告无 WARN 诊断；`:9090/actuator/health` 中限流与撤销实现均为 Redis 版、`trusted-proxies` 数量正确。
- [ ] 伪造 `X-User-Id` / `X-Tenant-Id` / `X-Gray-Tag` / `X-Forwarded-For` 请求验证：下游收不到伪造头，限流与黑名单按真实 IP 生效。

参考：[启动诊断](../diagnostics.md) · [chaos-gateway 安全模型](../modules/chaos-gateway.md) · [配置参考](../configuration-reference.md)
