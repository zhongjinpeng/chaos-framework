# chaos-web-reactive

## 职责

面向 Spring WebFlux 响应式业务微服务的全栈治理模块（包 `com.chaos.web.reactive`）：

- **统一响应封装与 OpenAPI 模型对齐**：`ReactiveResultHandler`（继承 `ResponseBodyResultHandler`，`order = -1`），自动将非 `ApiResult`、非 `HttpEntity`/`Resource`/`byte[]` 的 `Mono` / `Flux` / 同步控制器返回包装为统一 `ApiResult`（携带当前请求 `traceId`）；支持 `@IgnoreReactiveWrap` 注解与路径白名单跳过（默认排除 `/actuator/**`、`/v3/api-docs/**`、`/swagger-ui/**`），自动跳过 SSE / NDJSON 流式响应；存在 SpringDoc WebFlux 时自动将接口 OpenAPI Schema 包装为 `ApiResult<T>`。
- **统一全局异常处理与国际化**：`ReactiveGlobalExceptionHandler`（`@RestControllerAdvice`），处理 `ChaosException`、`WebExchangeBindException`、`ConstraintViolationException`、`ServerWebInputException`、数据写入冲突（409）、Spring `ErrorResponse` 异常及未知异常，接入 `chaos-core` 中英文错误消息资源包，输出与 Servlet MVC 完全一致的 `ApiResult<Void>`。
- **全链路 Trace、可信代理与全信号 SLF4J MDC 桥接**：`ReactiveTraceWebFilter`（`HIGHEST_PRECEDENCE + 2`）解析 `traceparent`、`tracestate`、`baggage`、`X-Trace-Id`，按 `chaos.web.forwarding.*` 可信代理规则采信客户端 IP、`X-Tenant-Id`、`X-User-Id` 与 `X-Gray-Tag`，写入 Reactor `Context`（`ReactiveRequestContext.current()`）并在响应式算子全信号边界自动桥接/清理 SLF4J MDC（`traceId`、`spanId`、`tenantId`、`userId`、`grayTag`）。跨线程 MDC 依赖 Reactor 自动上下文传播：类路径存在 `io.micrometer:context-propagation`（Actuator 会传递引入）时，自动配置注册 `ReactiveMdcThreadLocalAccessor`，并在应用未显式设置 `spring.reactor.context-propagation` 时调用 `Hooks.enableAutomaticContextPropagation()`，`Mono.fromFuture`、第三方客户端回调等非 Reactor 线程上的日志同样带有 trace 字段；显式设为 `limited` 时只注册访问器，不开启自动传播。框架不再安装作用于整个 JVM 的 `Schedulers.onScheduleHook`；`ReactiveAccessLogWebFilter` 输出结构化 `event=request_timing` 耗时日志。
- **响应式资源服务器认证与撤销校验**：`ReactiveBearerAuthenticationWebFilter`（`chaos.security.*`、`chaos.security.token.*` 与 `spring.security.oauth2.resourceserver.*`，与 Servlet 和网关共用；`chaos.security.enabled` 默认开启，未配置 `jwk-set-uri` 时启动报错，不需要鉴权的服务显式设为 `false`），支持自包含 **JWT 验签 + Redis JWT 黑名单实时撤销检查**（默认 fail-closed）以及 **Opaque 远程内省 + 本地有界缓存**（内省成功后同样按 `jti`、缺失时按 token 摘要检查黑名单，命中即 401 并剔除本地内省缓存，开关复用 `chaos.security.token.jwt.revocation-check-enabled` / `revocation-fail-open`），验签通过后将认证主体身份写入响应式请求上下文。
- **响应式租户状态门禁**：配合 `chaos-tenant` 提供 `ReactiveTenantAccessWebFilter`（`chaos.tenant.filter.*`，与 Servlet 共用），在响应式入口执行租户状态 fail-closed 准入与歧义路径拒绝。
- **Jackson 脱敏与长整型精度保护**：自动对齐 `@Sensitive` 敏感字段序列化脱敏与 `chaos.web.safe-long-serialization` 超出 JS 安全整数范围转字符串能力。
- **非阻塞限流与幂等（含 Redisson / ReactiveRedis 双桥接）**：`ReactiveRateLimitWebFilter` 与 `ReactiveIdempotentWebFilter`，同时支持 `ReactiveStringRedisTemplate` 原生响应式 Redis 与 `chaos-redis-starter` Redisson 桥接（幂等 key 自动按租户与用户隔离，非法 key 返回 400，响应状态码 ≥ 400 或异常时按持有者令牌安全释放占位）。
- **受治理 `@LoadBalanced WebClient`**：自动为 `WebClient.Builder` 与 `@LoadBalanced WebClient.Builder`（`chaos.cloud.web-client.*`、`chaos.cloud.service-token.*`，熔断参数见 `chaos.resilience.*`）织入 W3C Trace / 租户 / 用户 / `X-Gray-Tag` 透传、灰度实例优先路由（`GrayTagServiceInstanceListSupplier`）以及按目标服务隔离的断路器与并发舱壁。
- **XSS 与安全响应头**：`ReactiveSecurityWebFilter` 写入 `X-Content-Type-Options: nosniff`、`X-Frame-Options: DENY`、`Referrer-Policy: no-referrer`；输入处理由 `chaos.web.xss-mode` 决定：`REJECT`（默认）用 chaos-core `XssSanitizer` 检测查询参数中的 HTML 标签起始、`on*=` 事件属性与 `javascript:`/`vbscript:`/`data:text/html` 伪协议（先解码字符实体、去除空白与控制字符）并返回 400；`ESCAPE` 与 Servlet 栈 `chaos.web.xss-enabled=true` 使用同一转义规则，转义查询参数、表单参数与非协议请求头后继续处理。

## 依赖方式

引入能力/场景入口 `chaos-cloud-reactive-starter`（CLI 可直接用 `./scripts/chaos create project <name> --template reactive-service` 生成工程）：

```xml
<dependency>
    <groupId>com.chaos</groupId>
    <artifactId>chaos-cloud-reactive-starter</artifactId>
</dependency>
```

> `chaos-cloud-reactive-starter` 已聚合 `chaos-autoconfigure`、`chaos-web-reactive`、`chaos-trace`、`chaos-tenant`、`chaos-security-api`、`chaos-security-redis`、WebFlux、OAuth2 Resource Server / JOSE、`oauth2-oidc-sdk`、LoadBalancer、Actuator 与 Validation；不可与基于 Servlet 的 `chaos-web-starter` / `chaos-web-service-starter` 同服务混用。生产多实例部署请配合 `spring-boot-starter-data-redis-reactive` 或 `chaos-redis-starter` 提供共享 Redis 能力。

## 配置

```yaml
chaos:
  tenant:
    filter:
      enabled: true
      exclude-paths:
        - /actuator/**
        - /error
  web:
    safe-long-serialization: true
    response-wrap-enabled: true
    response-wrap-exclude-paths:
      - /actuator/**
      - /v3/api-docs/**
      - /swagger-ui/**
    trace-enabled: true
    request-timing-enabled: true
    xss-enabled: true
    forwarding:
      trusted-proxies:
        - 10.0.0.0/8
      trust-identity-headers: false
      trust-gray-header: false
    rate-limit:
      enabled: true
      default-permits-per-second: 100
      fail-open: true
      exclude-paths:
        - /actuator/health/**
    idempotent:
      enabled: true
      header-name: Idempotency-Key
      ttl: 10m
      methods: [POST]
  security:
    enabled: true
    token:
      type: jwt
      jwt:
        revocation-check-enabled: true
        revocation-fail-open: false
    permit-all:
      - /actuator/health/**
  cloud:
    web-client:
      load-balanced: true
  resilience:
    enabled: true
    failure-rate-threshold-pct: 50
    max-concurrent-calls: 100
    call-timeout: 3s
spring:
  security:
    oauth2:
      resourceserver:
        jwt:
          issuer-uri: https://auth.example.com
          jwk-set-uri: http://auth-server:9000/oauth2/jwks
          audiences:
            - chaos-client
```

## 示例

幂等响应回放与开放 API 签名默认关闭，语义与 Servlet 栈一致：

```yaml
chaos:
  web:
    idempotent:
      include-payload-digest: true   # 同一 Idempotency-Key 换了请求内容返回 422（COMMON_IDEMPOTENT_PAYLOAD_MISMATCH）
      replay:
        enabled: true          # 重复请求返回首次响应；流式或超过 max-body-size 的响应仍返回 409
        max-body-size: 64KB
  security:
    api-signature:
      enabled: true            # 命中路径以签名代替 Bearer 认证，当前用户为 app:<appKey>
      paths: ["/open/**"]
      clients:
        - app-key: partner-a
          secret: ${PARTNER_A_SECRET}
          tenant-id: tenant-a
          permissions: ["order:create"]
```

生产环境两者都需要 `chaos-redis-starter`（快照与 nonce 存储）。WebFlux 签名失败只上报指标，不发布审计事件；调用方较多时注册 `ApiCredentialProvider` Bean。

**字典翻译**默认开启：标注 `@Dict` 的响应字段追加 `<字段名>Label`，枚举字典用 `chaos.web.dict.enums` 登记，数据库等来源注册 `DictionaryProvider` Bean；`chaos.web.dict.endpoint-enabled=true` 开放 `GET /api/dicts/items`。存在非枚举来源时，响应序列化在弹性线程池执行，不阻塞 Netty 线程；`WebClient` 请求体不受影响。

**SSE 推送**由 `chaos.web.push.enabled=true` 开启，接口与 Servlet 栈相同（`POST /api/push/tickets`、`GET /api/push/connect`），业务注入 `ReactivePushService`，断线补发注册 `ReactivePushReplayHandler`。每个连接最多缓冲 256 条消息且严格按发布顺序写出，慢客户端写满后丢弃新消息并计入 `chaos.push.dropped{reason="queue-full"}`（连接保留，与 Servlet 栈一致）；心跳按连接合并，读取跟不上时不堆积；连接完成、出错、超时或取消时都会释放槽位。生产环境需要 `chaos-redis-starter`。

**操作日志** `@OperationLog` 可用于返回 `Mono` / `Flux` 的方法（需 `chaos-audit-starter`），在订阅完成、失败或取消时记录最终结果；字段级数据变更按线程收集，响应式方法不记录。

服务间调用令牌只附加到 `@LoadBalanced WebClient.Builder`，不会发往外部域名：

```yaml
chaos:
  cloud:
    service-token:
      mode: relay   # none（默认）| relay 透传当前用户令牌（需开启 chaos.security.enabled）| client-credentials
          # client-credentials 模式：
          # auth-server-url: http://auth-server:9000
          # client-id: inventory-service
          # client-secret: ${INVENTORY_CLIENT_SECRET}
```

请求已带 `Authorization` 时不覆盖；获取令牌失败时调用失败，不会降级为匿名请求。需要自定义时注册 `ReactiveServiceTokenProvider` Bean。

读取响应式上下文与注入受治理 `@LoadBalanced WebClient.Builder`：

```java
@RestController
@RequestMapping("/api/catalog")
public class CatalogController {

    private final WebClient webClient;

    public CatalogController(@LoadBalanced WebClient.Builder loadBalancedWebClientBuilder) {
        this.webClient = loadBalancedWebClientBuilder.baseUrl("http://inventory-service").build();
    }

    @GetMapping("/detail")
    public Mono<CatalogItemVO> detail(@RequestParam String skuCode) {
        return ReactiveRequestContext.current()
                .flatMap(ctx -> webClient.get()
                        .uri("/api/inventories/detail?skuCode={sku}", skuCode)
                        .retrieve()
                        .bodyToMono(CatalogItemVO.class));
    }
}
```

## 注意事项

- 限流 key 为"认证用户（未认证时为客户端 IP）+ 处理方法"：`/orders/1` 与 `/orders/2` 共用一个桶，换路径变量无法绕过限流，随机路径也不会撑爆计数 key。路由标识由 `ReactiveRateLimitRouteResolver` Bean 解析（默认 `HandlerMethodRateLimitRouteResolver` 取处理方法签名，无法解析时归入同一个兜底桶），可以声明同类型 Bean 替换。拒绝指标 `chaos.ratelimit.rejected` 的 `dimension` 为 `user` 或 `ip`。
- 只有令牌本身无效（`BadJwtException`）才返回 401；JWKS 拉取失败、超时等返回 503（指标 reason `auth-unavailable`）。未知 `kid` 触发的 JWKS 重新拉取有 30 秒最短间隔、并发合并与 5 秒超时。
- 不带终端用户的 `client_credentials` 服务令牌以客户端身份认证，不覆盖可信代理透传的租户与用户（与 Servlet 端一致）。

- 在 Spring Cloud Gateway 进程中（类路径存在 `GlobalFilter` 时），`ChaosWebReactiveAutoConfiguration` 自动让位给 Gateway 自带的鉴权/限流/降级链，避免双栈过滤器冲突。
- 未提供响应式 Redis 或 Redisson 时回退注册内存版限流器、内存幂等仓储与 `NoopJwtRevocationService`，在生产模式下会被 `ProductionSafetyEnforcer` 拦截阻断启动。
- `@Permission` / `@RequireAccess` / `@DataScope` AOP 切面依赖线程绑定的安全上下文，不要在 WebFlux 响应式链路中使用；响应式服务通过网关粗粒度鉴权、`ReactiveBearerAuthenticationWebFilter` 与显式 `ReactiveRequestContext.current()` 完成授权校验。
