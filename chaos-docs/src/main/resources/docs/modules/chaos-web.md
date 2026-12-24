# chaos-web

## 职责

> 相关能力：[字典与枚举翻译](../capabilities/dictionary.md)（`web.dict`）· [服务端推送（SSE）](../capabilities/server-push.md)（`web.push`）

Servlet MVC 增强：统一返回、异常处理、校验、Trace、访问日志、限流、幂等、XSS（可选）。

仅在 Servlet Web 应用中生效（`@ConditionalOnWebApplication(type = SERVLET)`），WebFlux 网关不会注册这些组件。

## 依赖方式

引入 chaos-web-starter。

```xml
<dependency>
    <groupId>com.chaos</groupId>
    <artifactId>chaos-web-starter</artifactId>
</dependency>
```

如果是业务应用，优先使用对应 starter；如果是 domain/application 纯接口依赖，才直接依赖功能模块。

## 配置

```yaml
chaos:
  web:
    trace-enabled: true
    response-wrap-enabled: true
    request-timing-enabled: true
    # 默认关闭：输入端转义会污染入库数据，且覆盖不到 JSON 请求体
    xss-enabled: false
    xss-exclude-paths: []
    forwarding:
      # 可信代理（网关、Ingress、SLB）IP/CIDR；为空时客户端 IP 一律取 remoteAddr
      trusted-proxies:
        - 10.0.0.0/8
      # 是否信任可信代理透传的 X-User-Id / X-Tenant-Id，默认 false
      trust-identity-headers: false
    rate-limit:
      enabled: true
      default-permits-per-second: 100
      max-local-keys: 10000
    idempotent:
      ttl: 5m
      max-local-keys: 10000
```

| 配置 | 默认值 | 说明 |
| --- | --- | --- |
| `chaos.web.forwarding.trusted-proxies` | 空 | 只有直连对端命中该列表时才解析 `X-Forwarded-For`，并从右向左取第一个非可信地址 |
| `chaos.web.forwarding.trust-identity-headers` | `false` | 开启后，仅当直连对端命中 `trusted-proxies` 时才采纳 `X-User-Id`/`X-Tenant-Id` |
| `chaos.web.forwarding.trust-gray-header` | `false` | 默认仅采信来自 `trusted-proxies` 的 `X-Gray-Tag`；内网直连联调可显式开启 |
| `chaos.web.xss-enabled` | `false` | 默认关闭（推荐输出端按上下文编码） |

### Swagger OAuth2 登录

`chaos-web-starter` 已包含 springdoc。开发或测试环境可以声明多个 OAuth2 密码登录入口，Swagger UI 会分别展示，
任意一个方案授权成功后都可以携带 Bearer token 调用接口：

```yaml
chaos:
  openapi:
    oauth2:
      enabled: true
      # 业务服务与网关分端口时，统一为相对 token-url 补充网关地址；绝对 URL 不会被覆盖
      token-url-base: http://localhost:9090
      # 只填会下发到浏览器的公开占位值；真实凭据由网关按 token-url 注入
      client-id: gateway-injected
      client-secret: gateway-injected
      scopes:
        read: 读取数据
        write: 修改数据
      schemes:
        webOAuth2:
          token-url: /api/v1/auth/web/token
          description: Web 用户登录
        managementOAuth2:
          token-url: /api/v1/auth/management/token
          description: 管理端用户登录
```

配置生成密码登录、安全范围和全局安全要求，并把 client 占位值与全部 scope 预填到 Swagger UI。Swagger UI 只支持
一组全局 client 参数，因此多个登录方案共用占位值；网关根据 token URL 在服务端覆盖为对应的真实客户端凭据。
`client-secret` 会发送到浏览器，严禁填写真实密钥。该能力默认关闭，生产环境还应设置
`springdoc.api-docs.enabled=false` 与 `springdoc.swagger-ui.enabled=false`。

### Gateway CORS

开发环境如果从业务服务端口直接打开 Swagger UI，可由框架自动接入 Spring Cloud Gateway 的原生全局 CORS 配置：

```yaml
chaos:
  gateway:
    cors:
      enabled: true
      allowed-origins:
        - http://localhost:8081
        - http://127.0.0.1:8081
```

默认允许 `GET`、`POST`、`OPTIONS` 以及 `Authorization`、`Content-Type`、`Accept` 请求头，并允许凭据；
开启后必须配置精确的 `allowed-origins`，不会默认开放跨域访问。若应用已经配置
`spring.cloud.gateway.server.webflux.globalcors.cors-configurations`，同路径的原生配置优先。

## 安全模型

### 身份请求头

`X-User-Id`、`X-Tenant-Id` 默认**不被信任**。如果无条件读取这两个头写入 `RequestContext`，
攻击者伪造请求头即可冒充任意用户、跨租户读写数据（MyBatis 租户插件读取 `RequestContext`），并污染审计。

现在身份只来自：

1. 认证结果（`chaos-security` 的 `SecurityContextRequestFilter`）；或
2. 同时满足 `trust-identity-headers=true` 且直连对端命中 `trusted-proxies` 的上游透传。

启用第 2 种方式时，网关必须先删除外部请求携带的同名请求头（`chaos-gateway` 已默认处理）。

所有租户 ID、用户 ID 在进入 `RequestContextSnapshot` 时都会经过白名单 `[A-Za-z0-9_.:@-]{1,128}` 校验，
包含引号、空白、换行等字符的值会被视为缺失。

### 客户端 IP

`ClientIpResolver` 被 `TraceFilter`（MDC `ip`）和 `DefaultRateLimitKeyResolver` 共享。未配置可信代理时直接使用
`remoteAddr`。如果服务前面有反向代理，二选一：

- 配置 `chaos.web.forwarding.trusted-proxies`；或
- 使用 Spring Boot `server.forward-headers-strategy=native`，由容器改写 `remoteAddr`（此时不要再配置 `trusted-proxies`）。

## 统一响应与异常

- `ResultResponseBodyAdvice` 只在选中 Jackson 转换器时包装；`String`、`byte[]`、`Resource`、`StreamingResponseBody`
  以及 Spring Boot `ErrorController`、Actuator、springdoc 响应不包装。
- `GlobalExceptionHandler`：
  - Spring `ErrorResponse` 类异常（`ResponseStatusException`、`NoResourceFoundException`、`MaxUploadSizeExceededException` 等）
    沿用自身状态码，4xx 只记 debug 日志；
  - `AccessDeniedException` / `AuthenticationException` 原样抛出，交给 Spring Security 返回 401/403；
  - 5xx 的 `ChaosException` 记录 error 日志和堆栈，响应只返回错误码默认消息，不回显内部信息；
  - 405、415 分别使用 `COMMON_METHOD_NOT_ALLOWED`、`COMMON_UNSUPPORTED_MEDIA_TYPE` 响应码；
  - 所有对外文案统一经 `ErrorMessageResolver` 解析，详见下文"错误文案国际化"。
- `JacksonCustomizer` 是 `JsonMapperBuilderCustomizer`，只追加 `@Sensitive` 脱敏模块并关闭日期时间戳输出（Jackson 3 已内置 `java.time` 支持），
  不会覆盖 Boot 注册的模块、`@JacksonComponent` 和自定义 Module Bean。

## 幂等

```java
@Idempotent                     // 默认要求 Idempotency-Key 请求头，缺失返回 400
@PostMapping("/orders")
public OrderDTO create(@RequestBody CreateOrderCommand command) { ... }

@Idempotent(requireKey = false) // 缺少 key 时跳过幂等校验
@PostMapping("/orders/draft")
public OrderDTO draft() { ... }

@Idempotent(replay = false)     // 开启全局回放时，本接口的重复请求仍返回 409
@PostMapping("/captcha")
public CaptchaDTO captcha() { ... }
```

- 幂等 key 格式：`idem:{method}:{path}:t={tenantId}:u={userId}:{key}`，不同用户、租户使用相同 key 不会互相阻塞；开启 `chaos.web.idempotent.include-payload-digest=true` 时，还会校验请求查询参数与请求体的 SHA-256 指纹：同一 `Idempotency-Key` 携带不同请求内容返回 `422`（`COMMON_IDEMPOTENT_PAYLOAD_MISMATCH`）。
- 不再使用 traceId 兜底（traceId 每个请求都不同，等于没有保护）。
- 请求头 key 允许 1-128 个非空格可打印 ASCII 字符。带了 key 但格式非法（超长、含空白或非 ASCII）时返回 400（4.4.0 起，与 WebFlux 一致；此前当作没带 key，`requireKey = false` 的接口会悄悄失去幂等保护）。自定义 `IdempotentKeyGenerator` 不受这条约束。
- 引入 springdoc 时，Chaos 会在 Swagger 中为 `@Idempotent` 接口自动添加 `Idempotency-Key` 请求头输入框；
  `requireKey` 决定是否必填，配置了注解固定 `key` 的接口不要求调用方传入。
- 每个新的业务操作使用新 key；网络重试或超时重发同一次操作时复用原 key。Swagger 不会自动生成随机值，
  避免每次重试换 key 后绕过幂等保护。
- 占位获取与失败释放采用 `IdempotentRepository#acquire` 与 `release(key, ownerToken)` 持有者令牌安全释放：请求失败（抛异常或响应状态码 >= 400）后仅当持有者令牌匹配才删除占位，绝不会误删并发或后续重试请求已重新获取的占位。

### 重复请求响应回放

默认重复请求返回 409。客户端因网络超时重发时拿到 409，并不能据此判断第一次是否成功，只能再调一次查询接口对账。
开启回放后，重复请求直接返回首次执行的状态码、响应体和 `stored-headers`（支持多值响应头，默认 `Location`），并带上 `Idempotency-Replayed: true`：

```yaml
chaos:
  web:
    idempotent:
      include-payload-digest: false
      replay:
        enabled: true       # 默认 false
        max-body-size: 64KB # 超出上限时自动放弃缓冲，不阻碍原始流式写出，重复请求退回 409
```

- 首次请求仍在执行中时返回 409（还没有快照可回放），稍后重试即可拿到回放结果。
- `IdempotentResponseReplayFilter` 使用有界流式旁路缓冲 `BoundedBodyCaptureResponseWrapper`：响应写出时透传底层输出流并仅在 `max-body-size` 上限内旁路复制字节，超出上限立即停止复制并计入 `chaos.idempotent.record.skipped{reason="too-large"}`，杜绝大文件导出时整包缓冲引发 OOM。
- 完整支持 Spring MVC 异步控制器返回值（`CompletableFuture`、`DeferredResult`、`Callable`），在异步 `ASYNC` 派发完成后准确采集最终状态码与响应体。
- 集群部署必须配合 `chaos-redis-starter`：内存快照只存在于单个实例上，生产模式下会被 ProductionSafety 阻断启动。
- 完整边界见 [幂等能力文档](../capabilities/idempotency.md)。

## 错误文案国际化

```yaml
chaos:
  web:
    i18n:
      enabled: true      # 默认 true
      default-locale: "" # 留空 = 按 Accept-Language；填 zh-CN / en 则固定
```

- 查找顺序：应用 `MessageSource` → 框架内置资源包 → 错误码 `message()`。
- 内置错误码 key 为 `chaos.error.common.<枚举名转短横线>`，业务错误码默认 key 为 `chaos.error.<code>`。
- 业务在自己的 `messages.properties` 中定义同名 key 即可覆盖任意框架文案。
- 完整说明见 [错误文案国际化](../capabilities/i18n.md)。

## 限流

```java
@RateLimit(permitsPerSecond = 50)
public Map<String, Object> ping() {
    return Map.of("ok", true);
}
```

限流维度：方法签名 + 租户 + 用户（已认证）或客户端 IP（匿名）。

## Micrometer Tracing 集成

应用引入 `micrometer-tracing`（Brave 或 OpenTelemetry bridge）后：

- 自动注册 `CurrentSpanProvider`，`TraceFilter` 直接沿用 Micrometer 当前 span 的 traceId/spanId；
- `TraceFilter` 顺序调整为 `HIGHEST_PRECEDENCE + 2`，位于 Boot `ServerHttpObservationFilter` 之后；
- MDC `traceId`/`spanId`、响应头和 `Result.traceId` 与 APM 平台保持一致，不再出现两套 ID 互相覆盖。

## 示例

```java
@GetMapping("/orders")
public PageResult<OrderDTO> pageOrders(PageQuery query) {
    return new PageResult<>(records, total, query.pageNo(), query.pageSize());
}
```

Trace 请求头：

```bash
curl -H 'traceparent: 00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01' \
  -H 'baggage: tenant=acme,gray=beta' \
  http://localhost:8080/ping
```

## 扩展点

- 覆盖 `ClientIpResolver` 可接入自定义代理拓扑。
- 覆盖 `RateLimitKeyResolver` 可调整限流维度。
- 覆盖 `RateLimiter` 可接入 Redis、Sentinel、网关或其他限流组件。
- 覆盖 `IdempotentKeyGenerator` 可调整幂等 key 规则。
- 覆盖 `ErrorMessageResolver` 可把错误文案接到配置中心等外部来源。
- 注册 `CurrentSpanProvider` Bean 可接入其他追踪系统。

## 注意事项

- 未引入 Redis 时默认使用内存限流器和内存幂等仓储，仅适合单实例或本地开发；生产模式下默认阻断启动（见 [chaos-autoconfigure](chaos-autoconfigure.md)）。
- 内存限流器、内存幂等仓储达到 `max-local-keys` 后淘汰最久未使用 / 最早写入的 key，不再拒绝所有新 key。
- 请求结束时 `TraceFilter` 会调用 `ContextPropagation.clearAll()`，清理租户、数据权限、耗时统计等所有注册的线程上下文。
- 非法的 `X-Trace-Id`（非 `[A-Za-z0-9_-]{1,64}`）会被丢弃并重新生成，不会写回响应头。
- 响应头会写回 `X-Trace-Id`、`X-Span-Id`、`traceparent` 和 `tracestate`，便于调用方定位链路。

## 默认安全行为约定

| 行为约定 | 影响 | 接入方式 |
| --- | --- | --- |
| 身份请求头默认不信任 | 依赖网关透传 `X-User-Id`/`X-Tenant-Id` 且未引入认证的服务拿不到身份 | 引入 chaos-security，或配置 `forwarding.trusted-proxies` + `trust-identity-headers=true` |
| `@Idempotent` 缺少 key 返回 400 | 未传 `Idempotency-Key` 的客户端 | 客户端补充请求头，或设置 `requireKey = false` |
| XSS 过滤默认关闭 | 依赖输入端转义的旧页面 | 显式配置 `chaos.web.xss-enabled=true`，并尽快改为输出端编码 |
| 通用失败码改为 COMMON_* | 按数字响应码判断的调用方 | 按语义码判断业务原因，按 HTTP 状态判断请求类别 |


## 长整型 JSON 精度

`chaos.web.safe-long-serialization=true` 将绝对值超过 JavaScript 安全整数边界 9007199254740991 的 Long 序列化为十进制字符串（包括 Long.MIN_VALUE/Long.MAX_VALUE）。范围内计数及其他数值类型保持数字，null 不变。默认开启（自 4.2.0 起，Servlet 与 WebFlux 一致）；需要保持旧契约的项目显式配置 `false`。

使用雪花 ID 的浏览器客户端必须把 ID 视为不透明字符串，兼容历史小 ID 的数字值，不执行 Number/parseInt 或算术。该选项是响应精度保护，不会恢复已经被浏览器舍入的请求数字；客户端应传原始字符串。

## 安全 XML 输出

`SecureXmlDocuments.serialize(document)` 将可信 DOM 输出为 UTF-8 XML，每次创建独立 Transformer，禁止外部 DTD 和 stylesheet 访问。与 `parse` 配合使用，业务错误由调用方映射；不执行模板业务校验。

## 业务错误码后缀映射

应用可注册 `new ConventionErrorCodeHttpStatusMapper(code -> code.startsWith("APP_"))`，
只对匹配谓词的业务码应用约定，其他码和 null 返回 null，继续走框架默认映射。
支持 `_NOT_FOUND`、`_FORBIDDEN`、`_CONFLICT`/`_DUPLICATE`、`_UNAUTHORIZED`/`_INVALID_TOKEN`、
`_RATE_LIMITED`、`_UNAVAILABLE`/`_TIMEOUT`，分别映射 404、403、409、401、429、503；其余业务拒绝为 400。
保留已有 `_DUPLICATE_` 中缀和 `_CONCURRENT_MODIFICATION` 冲突映射。映射器只选择 HTTP 状态，
限流重试时间及 Retry-After 响应头由限流实现提供。

异常分类、审计事务与安全诊断的当前约定见 [异常可靠性](../exception-reliability.md)。
