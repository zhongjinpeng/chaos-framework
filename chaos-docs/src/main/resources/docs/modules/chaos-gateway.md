# chaos-gateway

## 职责

统一鉴权、灰度、限流入口、黑名单、访问日志、Trace 透传，以及按路由的粗粒度 RBAC/ABAC 鉴权。

## 依赖方式

引入 chaos-gateway-starter。

```xml
<dependency>
    <groupId>com.chaos</groupId>
    <artifactId>chaos-gateway-starter</artifactId>
</dependency>
```

如果只复用过滤器或配置属性，可以直接依赖 `chaos-gateway`。

如需从 Nacos 动态加载 Gateway 路由，追加 `chaos-cloud-nacos-starter`：

```xml
<dependency>
    <groupId>com.chaos</groupId>
    <artifactId>chaos-cloud-nacos-starter</artifactId>
</dependency>
```

## 配置

```yaml
chaos:
  gateway:
    gray-enabled: true
    gray:
      # 默认 false：剥离外部客户端伪造的 X-Gray-Tag，仅按网关规则打标
      allow-external-gray-tag: false
      rules:
        - tag: canary
          tenants: [tenant-vip]
          path-pattern: /api/orders/**
    whitelist:
      - /actuator/health/**
      - /oauth2/**
    blacklist:
      - 10.0.0.10
      - 10.0.1.0/24
    # 入站请求中无条件剔除的内部身份与治理请求头，只能由网关在认证与灰度打标后写入
    internal-headers:
      - X-User-Id
      - X-Tenant-Id
      - X-Gray-Tag
    # 拒绝 ..、%2e、%2f、;、反斜杠等歧义路径（400）
    reject-ambiguous-path: true
    rate-limit:
      enabled: true
      fail-open: false          # 默认 false（4.4.0 起）：限流存储故障时返回 429
      default-permits-per-second: 100
      max-local-keys: 10000
      # 鉴权之前按客户端 IP 限流（每秒许可数），0 关闭（默认）；防止随机 token 洪水打到授权服务器
      pre-auth-permits-per-second: 0
      # 与鉴权白名单相互独立，登录接口虽然免鉴权但仍会被限流
      skip-paths:
        - /actuator/health
      key-types:
        - route
        - tenant
        - user
        - ip
      rules:
        - id: order-api
          path-pattern: /order/**
          permits-per-second: 200
          key-types:
            - route
            - tenant
            - user
    fallback:
      enabled: true
      include-unhandled: true
    resilience:
      # 按路由 ID 覆盖默认熔断/舱壁/超时预算策略
      rules:
        example-order-service:
          max-concurrent-calls: 200
          call-timeout: 3s
    tenant:
      enabled: true
      fail-closed: true
      header-name: X-Tenant-Id
      # 已认证但 token 无租户 claim 的请求携带 X-Tenant-Id 默认返回 403；平台用户切租户时显式设为 true
      allow-authenticated-tenant-selection: false
  security:
    enabled: true
    token:
      type: jwt
      jwt:
        revocation-check-enabled: true
        clock-skew: 60s
  web:
    forwarding:
      # 网关前置代理（Nginx/SLB）地址，只有来自这些地址的 X-Forwarded-For/X-Real-IP 才被采信；默认为空
      trusted-proxies:
        - 10.0.0.0/8
  resilience:
    enabled: true
    failure-rate-threshold-pct: 50
    sliding-window-size: 20
    minimum-number-of-calls: 10
    wait-duration-in-open-state: 15s
    permitted-number-of-calls-in-half-open-state: 5
    max-concurrent-calls: 0
spring:
  security:
    oauth2:
      resourceserver:
        jwt:
          jwk-set-uri: http://auth-server:9000/oauth2/jwks
          # 期望的签发方与受众，生产环境必须配置
          issuer-uri: https://auth.example.com
          audiences:
            - chaos-client
          jws-algorithms:
            - RS256
```

Redis/reference token 网关鉴权使用 opaque introspection：

```yaml
chaos:
  security:
    token:
      type: opaque
      opaque:
        # 成功结果本地缓存时长（取与 token exp 的较小值），0 表示不缓存
        cache-ttl: 30s
        cache-max-size: 10000
        # introspection 调用整体超时
        read-timeout: 3s
spring:
  security:
    oauth2:
      resourceserver:
        opaquetoken:
          introspection-uri: http://auth-server:9000/oauth2/introspect
          client-id: chaos-client
          client-secret: chaos-secret
```

Gateway 代理浏览器或其他不应持有客户端密钥的调用方访问 token 端点时，可以按路由注入保密客户端凭据：

```yaml
spring:
  cloud:
    gateway:
      server:
        webflux:
          routes:
            - id: web-login
              uri: http://auth-server:9000
              predicates:
                - Path=/api/v1/auth/web/token
              filters:
                - RewritePath=/api/v1/auth/web/token, /oauth2/token
                - OAuth2ClientAuthentication=web

chaos:
  gateway:
    oauth2-clients:
      web:
        client-id: web
        client-secret: ${WEB_CLIENT_SECRET}
        # 默认仅允许面向用户的密码/刷新/授权码/短信与邮箱验证码授权，禁止外部借网关凭据申请 client_credentials
        allowed-grant-types:
          - password
          - refresh_token
          - authorization_code
          - sms_code
          - email_code
```

`OAuth2ClientAuthentication` 会删除调用方传入的 `Authorization` 并注入所选注册的 Basic 凭据，同时校验表单中的 `grant_type`（缺失、重复或不在 `allowed-grant-types` 列表内直接返回 400）。非空请求体必须是 `application/x-www-form-urlencoded`，
multipart 等其他格式直接返回 400，避免网关与授权服务器解析出不同的 `grant_type`。
客户端选择必须固化在路由上，不能直接信任调用方提交的 `client_id`。`client-secret` 必须是原始密钥，
不能填写授权服务器存储的 BCrypt 摘要。

Nacos 动态路由配置：

```yaml
chaos:
  gateway:
    nacos-routes:
      enabled: true
      data-id: chaos-gateway-routes.yaml
      group: DEFAULT_GROUP
      timeout-ms: 3000
      fail-fast: false
      clear-on-empty: false
```

对应 Nacos `dataId` 内容使用 Spring Cloud Gateway 原生 `RouteDefinition` 结构：

```yaml
routes:
  - id: order-service
    uri: lb://order-service
    order: 0
    predicates:
      - name: Path
        args:
          _genkey_0: /order/**
    filters:
      - name: StripPrefix
        args:
          _genkey_0: "1"
    metadata:
      owner: order
```

## 示例

```bash
curl -H 'Authorization: Bearer eyJ...' \
  -H 'X-Trace-Id: trace-1' \
  -H 'traceparent: 00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01' \
  -H 'X-Gray-Tag: beta' \
  http://gateway:8080/order/orders
```

鉴权失败和黑名单命中时返回统一 JSON：

```json
{"code":"COMMON_UNAUTHORIZED","message":"unauthorized","data":null,"traceId":"...","timestamp":1710000000000}
```

限流命中时返回 429：

```json
{"code":"COMMON_TOO_MANY_REQUESTS","message":"too many requests","data":null,"traceId":"...","timestamp":1710000000000}
```

下游连接失败、超时或未知服务异常会由统一降级处理器输出 JSON：

```json
{"code":"COMMON_SERVICE_UNAVAILABLE","message":"service unavailable","data":null,"traceId":"...","timestamp":1710000000000}
```

租户被冻结、禁用、过期、删除或未知时，fail-closed 模式返回 403：

```json
{"code":"COMMON_FORBIDDEN","message":"forbidden","data":null,"traceId":"...","timestamp":1710000000000}
```

## 扩展点

- 优先注册 Spring Bean 覆盖默认实现。
- 不在业务代码中依赖 autoconfigure 类。
- 不跨层调用 infra 实现，domain/application 只依赖接口。
- 自定义同类型 `GlobalFilter` 可替换或扩展鉴权、灰度、黑名单和日志策略。
- 限流算法复用 chaos-core 的 `RateLimiter` SPI：默认 `InMemoryRateLimiter`（生产阻断），引入 `chaos-redis-starter` 后自动复用 `RedissonRateLimiter`；
  网关通过 `RateLimiterGatewayAdapter` 把阻塞式实现适配为 `GatewayRateLimiter`（非内存实现在 boundedElastic 上执行，避免阻塞事件循环）。
  需要原生响应式实现时直接覆盖 `GatewayRateLimiter` Bean。
- 客户端 IP 解析规则与 Servlet 服务一致，统一由 chaos-core 的 `ForwardedClientIpResolver` 实现；网关 `ClientIpResolver` 只负责读取请求并缓存结果。
- 网关只依赖 `chaos-security-api`（claim 名称、JWT 撤销 SPI），不再依赖 Servlet 版 chaos-security。
- 覆盖 `GatewayRateLimitKeyResolver` 可自定义 route、租户、用户、IP、路径等 key 生成策略。
- 覆盖 `TenantStatusProvider` 可接入租户中心、数据库或配置中心。
- 由下游资源服务验签、网关不验签的部署在网关设置 `chaos.security.enabled=false`（2.0.0 删除了只校验 Authorization 头存在性的 `validation-enabled` 模式）。
- 网关与业务服务共用令牌配置：`chaos.security.token.type=opaque` 加 `spring.security.oauth2.resourceserver.opaquetoken.*`
  即通过授权服务器 introspection 校验 Redis/reference token；JWT 模式读 `spring.security.oauth2.resourceserver.jwt.*`。
- 引入 `chaos-cloud-nacos-starter` 并设置 `chaos.gateway.nacos-routes.enabled=true` 后，Gateway 从 Nacos `dataId` 读取动态路由。
- `GatewayTraceFilter` 优先解析 W3C `traceparent`，并向下游同时写入 legacy header 和 W3C header。

## 安全模型

### 过滤器执行顺序

| 顺序 | 过滤器 | 职责 |
|---|---|---|
| HIGHEST | `GatewayTraceFilter` | 补齐 traceId，非法 `X-Trace-Id` 重新生成 |
| +1 | `GatewayAccessLogFilter` | 访问日志（`X-Request-Id` 只记录合法格式） |
| +5 | `GatewayRequestSanitizeFilter` | 拒绝歧义路径、无条件剥离 `internal-headers`（`X-User-Id`/`X-Tenant-Id`/`X-Gray-Tag`，原始值暂存交换属性）、按可信代理解析客户端 IP |
| +10 | `BlacklistFilter` | IP / CIDR 黑名单拦截并发布审计事件 |
| +20 | `GatewayPreAuthRateLimitFilter` | 鉴权前按客户端 IP 限流（`rate-limit.pre-auth-permits-per-second` 大于 0 时生效，拒绝指标 `dimension=pre-auth`） |
| +30 | `JwtAuthenticationGatewayFilter` / `OpaqueTokenAuthenticationGatewayFilter` | 验签（强制要求 `exp`）或 introspection，以可信 claim 重写身份头 |
| +34 | `TenantGatewayFilter` | 租户状态 fail-closed 校验与租户身份一致性校验 |
| +35 | `AccessControlGatewayFilter` | 粗粒度鉴权：按路径+方法映射动作执行 RBAC/ABAC 判定：使用框架默认 `AuthorizationManager` 且没有动态策略源时在当前线程直接判定，配置 Redis 动态策略源或自定义 `AuthorizationManager` 时切到 boundedElastic，避免阻塞 Netty I/O 线程 |
| +40 | `GatewayRateLimitFilter` | 全局与路径级限流 |
| +45 | `GrayTagFilter` | 灰度防伪与规则染色（位于认证与租户校验之后、路由负载均衡之前） |
| 10100 | `GatewayResilienceFilter` | 路由级断路器、并发舱壁（SSE / WebSocket 长连接自动豁免）与超时预算 |

### 灰度防伪与全链路染色（`GrayTagFilter`）

`GrayTagFilter` 顺序为 `HIGHEST_PRECEDENCE + 45`，因此在它执行时请求已完成认证与租户一致性核验，可安全基于可信 `tenantId` / `userId` 打标：

1. 入站客户端自带的 `X-Gray-Tag` 首先在 `GatewayRequestSanitizeFilter` 被剥离（仅暂存于内部交换属性），默认 `chaos.gateway.gray.allow-external-gray-tag=false` **不信任任何外部传入的灰度头**，防止外部伪造请求头探测金丝雀节点。
2. 网关按 `chaos.gateway.gray.rules` 顺序匹配 `path-pattern`、`tenants`、`users`、`headers`，首条命中规则的 `tag` 经标识符安全清洗后写入出站 `X-Gray-Tag`；仅在内网压测显式开启 `allow-external-gray-tag=true` 且未命中规则时才回退采纳客户端灰度头。
3. 网关自身 LoadBalancer 与下游服务（`chaos-cloud-starter` / `chaos-cloud-reactive-starter`）中的 `GrayTagServiceInstanceListSupplier` 自动读取 `X-Gray-Tag`，优先路由至 Nacos 元数据 `chaos.gray=<tag>` 的灰度实例，目标服务无对应灰度实例时平滑回退基线实例。

### 身份请求头

下游服务信任 `X-User-Id`、`X-Tenant-Id`，因此这些请求头只能由网关写入：

1. `GatewayRequestSanitizeFilter` 无条件删除客户端传入的 `internal-headers`，原始值只保存在 exchange attribute 中，供租户过滤器与灰度过滤器在允许时参考。
2. 鉴权过滤器验签成功后，先删除再按 token claim 写入身份头；claim 缺失时不写入。`chaos.security.enabled=false` 时不透传任何身份头。
3. 白名单路径、`auth-enabled=false` 时下游收到的请求不包含任何身份头。

### 客户端 IP

- 未配置 `trusted-proxies` 时只使用 TCP 直连地址，所有 `X-Forwarded-For`/`X-Real-IP` 均被忽略。
- 直连地址命中可信代理时，把 `X-Forwarded-For` 与直连地址组成链路，从右往左跳过可信代理，第一个不可信地址即客户端 IP；最左侧的值可以被客户端任意伪造，不会被直接采用。
- 转发头中的值必须是 IP 字面量，主机名不会触发 DNS 解析。

### 路径匹配

所有过滤器通过 `GatewayWhitelistMatcher` 匹配路径。包含 `..`、`.`、`%2e`、`%2f`、`%5c`、`%25`、`;`、反斜杠的请求：

- `reject-ambiguous-path=true`（默认）时直接返回 400；
- 即使显式关闭 `reject-ambiguous-path=false`，歧义路径也**永远不会命中鉴权白名单或限流 `skip-paths`**，且在启用粗粒度鉴权并配置了 `access.rules` 时**直接以 403 拒绝**（绝不因“未命中规则”而绕过放行）。

### 租户一致性与平台用户切租户控制

1. **Token 含租户 claim**：以 token 中的租户为唯一可信来源，客户端请求头声明的租户与 token 不一致时直接返回 403。
2. **已认证但 Token 不含租户 claim**（如平台管理员、`client_credentials` 服务令牌）：默认 `chaos.gateway.tenant.allow-authenticated-tenant-selection=false`，若请求携带 `X-Tenant-Id` 请求头**默认直接返回 403**，防止无租户令牌任意伪造切换下游租户；确需支持平台管理员在网关切换租户时，需在确认下游具备跨租户权限核验的前提下显式开启 `allow-authenticated-tenant-selection=true`。
3. **匿名公开请求**（白名单外未认证且允许匿名）：才按请求头租户做状态校验并重写 `X-Tenant-Id`。这个租户是调用方自选的，记为 `SELECTED_TENANT_ID`，不写入 `AUTHENTICATED_TENANT_ID`，因此**不满足灰度规则或 ABAC 策略中的租户条件**；访问日志和 `TENANT` 维度限流仍回退使用它。

### Opaque token 错误分级

- token 无效（`BadOpaqueTokenException`）→ 401；无效 token 负缓存 10 秒，期间重复请求直接 401，不再调用授权服务器（指标 outcome `negative-hit`）；
- 授权服务器超时、宕机等 → 503，避免客户端误以为登录失效而清空登录态；这类失败不进负缓存；
- 同一 token 的并发缓存未命中合并为一次远程 introspection；
- 开启缓存后 token 撤销最多延迟 `cache-ttl` 生效。

### 粗粒度鉴权与动态 Redis 策略源

`chaos.gateway.access.enabled=true` 后，按 `rules` 把路径 + 方法映射成动作，交给 `AuthorizationManager` 判定（支持 `policy-source: redis` 从 `chaos:security:access:policies` 动态加载 ABAC 策略，且将可能阻塞的策略拉取移出 Netty 事件循环线程；纯内存的默认判定直接在当前线程完成）：

```yaml
chaos:
  gateway:
    access:
      enabled: true
      policy-source: redis
      policy-cache-ttl: 30s
      rules:
        - path: /api/orders/**
          methods: [GET]
          action: order:read
```

- 网关只依赖 `chaos-security-api`（及可选 `chaos-security-redis` 动态策略源），用 `AuthorizationManagerBuilder` 组装 RBAC + ABAC 策略，不依赖 Servlet 版 `chaos-security`；
- 主体来自 token 解析结果（`roles`、`permissions` claim），不读任何请求头；
- 存在访问规则时，任何含路径穿越或编码歧义的请求直接拒绝；正常规范化路径未命中规则时放行至下游；
- 动态策略缓存 TTL 到期后若 Redis 拉取失败，按 **fail-closed** 拒绝请求，不再无限期延用过期旧策略；
- 拒绝时返回 403 统一错误体，上报 `chaos.security.access.denied{source=gateway}` 并写审计事件；
- 细粒度授权（“只能改自己的订单”）仍由下游服务的 `@RequireAccess` 负责，见 [访问控制](../capabilities/access-control.md)。

### 路由级熔断与舱壁隔离（含长连接豁免）

`chaos.resilience.enabled=true`（默认开启）时，注册 `GatewayResilienceFilter`（`order = 10100`，位于路由解析之后、Netty 转发之前）：

- 按路由 ID 维护独立 `SlidingWindowCircuitBreaker` 与无锁 `SemaphoreBulkhead`，支持通过 `chaos.gateway.resilience.rules.<routeId>.*` 覆盖失败率阈值、窗口大小、最小样本数、冷却期、半开探测数、并发上限与 `call-timeout`；
- **SSE 与 WebSocket 长连接豁免**：`Accept: text/event-stream`（如 `/api/push/connect`）及 `Upgrade: websocket` 请求自动豁免并发信号量舱壁与短调用超时预算，避免少量长连接长时间占满路由并发槽位导致普通 REST 请求 429；
- 只将 `5xx`、下游异常或超时计入断路器失败率；熔断打开或超时返回统一 `503 ApiResult` JSON，并发舱壁满载返回统一 `429 ApiResult` JSON；
- 上报低基数指标 `chaos.resilience.calls{source=gateway}` 与 `chaos.resilience.state.transitions{source=gateway}`。

### 生产监控与 Prometheus 告警参考

建议在 Prometheus / Alertmanager 中为限流故障放行（`fail-open`）与熔断打开配置告警：

```yaml
groups:
  - name: chaos-gateway-alerts
    rules:
      - alert: ChaosGatewayRateLimitFailOpen
        expr: increase(chaos_ratelimit_errors_total{source="gateway",outcome="fail-open"}[2m]) > 0
        for: 1m
        labels:
          severity: warning
        annotations:
          summary: "Gateway rate limiter errored in fail-open mode"
      - alert: ChaosGatewayCircuitBreakerOpened
        expr: increase(chaos_resilience_state_transitions_total{source="gateway",outcome="open"}[5m]) > 0
        for: 0m
        labels:
          severity: critical
        annotations:
          summary: "Gateway route circuit breaker transitioned to OPEN"
```

## 注意事项

- JWT 校验错误分级：令牌本身无效（`BadJwtException`：格式、签名、过期、已撤销）返回 401；JWKS 拉取失败等其他 `JwtException` 返回 503，避免授权服务器抖动时客户端被迫清空登录态。未知 `kid` 触发的 JWKS 重新拉取有 30 秒最短间隔、并发合并与 5 秒超时，拉取失败后 30 秒内直接 503（指标 `chaos.security.auth.failed{reason="auth-unavailable"}`）。`Authorization` 头的 `Bearer` 前缀大小写不敏感。opaque 模式在 introspection（含本地缓存命中）后同样检查撤销黑名单（复用 `chaos.security.token.jwt.revocation-check-enabled` / `revocation-fail-open`），命中时返回 401 并剔除本地缓存。
- 生产环境必须配置 `jwk-set-uri`、`jwt.issuer-uri`、`jwt.audiences` 并提供 Redis JWT 黑名单（配置 `spring.data.redis.*`）：JWT 必须携带 `exp` claim，且在生产模式下未配置 `issuer-uri`/`audiences` 或仍使用 `NoopJwtRevocationService` 时**默认阻断启动**（可通过 `chaos.production-safety.*` 在迁移期临时降级为告警）。
- opaque token 模式必须配置 introspection URI 和客户端凭证；开启后 Gateway 会通过 introspection claim 透传 `X-User-Id` 与 `X-Tenant-Id`。
- 引入 Redis JWT 黑名单实现后，网关会检查已撤销 JWT，并在通过后向下游透传 `X-User-Id` 与 `X-Tenant-Id`。
- IP 黑名单支持精确 IP 和 CIDR；客户端 IP 解析规则见"安全模型 / 客户端 IP"，网关部署在代理之后时必须配置 `trusted-proxies`，否则黑名单和按 IP 限流看到的都是代理地址。
- Gateway 访问日志输出 method、path、status、traceId、ip、cost。
- Gateway 401/403 使用与 Web 层一致的响应结构，便于前端和调用方统一处理。
- Gateway 全局限流默认使用本地固定窗口，只适合单实例保护；生产集群建议覆盖为 Redis 或外部限流实现。
- 默认本地限流器有 `max-local-keys` 上限，超过上限后按 LRU 淘汰最久未访问的 key（被淘汰 key 计数重置），不会拒绝新 key，避免攻击者用大量随机 key 让全站 429。
- `rate-limit.fail-open=true` 时限流器异常会放行并输出 WARN 日志，优先保障可用性；设置为 `false` 时异常返回 429，优先保护后端。生产环境应对该告警日志配置监控。
- 限流跳过规则使用 `rate-limit.skip-paths`，不再复用鉴权白名单；升级后原本在白名单中的路径（例如登录接口）会开始参与限流。
- Gateway 租户状态校验在 JWT 鉴权后执行，以 token 租户为准，客户端声明的租户不一致时返回 403。
- `tenant.fail-closed=true` 时租户缺失、未知或不可访问都会返回 403；生产环境应保持开启。
- Gateway 统一降级处理器默认开启，会把连接失败、超时、未知主机等异常转换为 503 JSON；`fallback.include-unhandled=true` 时未知异常转换为 500 JSON。
- 如果业务需要完全接管 WebFlux 异常响应，可以注册自定义 `GatewayFallbackExceptionHandler` 或其他 `ErrorWebExceptionHandler`。
- Nacos 动态路由扩展包（`com.chaos.gateway.nacos`）在 `chaos-gateway` 中以 `nacos-client` optional 依赖隔离，未引入 `chaos-cloud-nacos-starter` 或 Nacos Config 时不会激活。
- Nacos 路由解析或监听刷新失败时默认保留上一次有效路由；`fail-fast=true` 只影响初始加载，适合生产环境阻止空路由或坏配置启动。
- `clear-on-empty=false` 时空配置不会清空当前路由，避免误删 Nacos 内容导致全量路由消失；确需以空配置清表时显式设置为 `true`。
- 路由配置会校验 `id`、`uri`、`predicates` 和重复 `id`；配置发布前建议在预发环境先验证。
- 接入 Nacos 动态路由只需追加 `chaos-cloud-nacos-starter` 并启用配置：

```yaml
chaos:
  gateway:
    nacos-routes:
      enabled: true
      data-id: chaos-gateway-routes.yaml
      group: DEFAULT_GROUP
      timeout-ms: 3000
      fail-fast: false
      clear-on-empty: false
```
- 白名单只放健康检查、认证端点和明确公开接口。
- 默认白名单只包含 `/actuator/health/**`；生产环境统一通过 `management.server.port: 9090` 拆分独立内部管理端口供 K8s 探针与 Prometheus `ServiceMonitor` 抓取，严禁在公网业务端口开放 `/actuator/prometheus`。
- 灰度标签由 `GrayTagFilter` 防伪剥离与规则染色后向下游透传，并与 `ChaosLoadBalancerAutoConfiguration`（Nacos `chaos.gray` 元数据）联动选路。
- `tracestate` 和 `baggage` 会原样向下游透传；不要在网关向 baggage 写入敏感信息。
