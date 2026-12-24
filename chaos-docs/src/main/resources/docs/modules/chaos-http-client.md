# chaos-http-client

## 职责

服务间 HTTP、Spring 6 `RestClient` 与 OpenFeign 调用适配模块（包 `com.chaos.http.client` 与 `com.chaos.http.client.feign`）：

- **受限 `RestClient` 客户端工厂**：`ServiceHttpClients` / `ServiceHttpClient`，强制统一连接与读取超时（`ServiceHttpDefaults`）、校验外部地址避免 SSRF 风险（`ServiceHttpAddress`）、禁止自动跟随 HTTP 重定向，并自动透传 `TraceHeaders.outgoing()`（含 W3C `traceparent`、`baggage`、租户、用户与 `X-Gray-Tag` 灰度标签）；
- **Spring 6 `RestClient` 与 `@HttpExchange` 声明式代理工厂**：`ServiceRestClients`，复用受治理连接池与弹性拦截器，内置有界流式响应读取（单响应最大 16 MiB 防恶意超大包 OOM）、可选服务间 Bearer 令牌注入、以及与 OpenFeign 完全对齐的 `ApiResult` / `DefaultApiResult` 信封自动拆包和 `ServiceErrorTranslator` 业务异常翻译；
- **OpenFeign 统一响应解包与错误翻译**：`ChaosFeignResultDecoder` 将下游返回的 `Result<T>` / `DefaultApiResult<T>` 信封解包为接口返回类型；`ChaosFeignErrorDecoder` 与 `ServiceErrorTranslator` 将下游失败编码（含 HTTP 非 2xx 或业务失败码）翻译为 `BizException`（`RemoteServiceErrorCode`）；
- **内部服务令牌透传**：`ServiceTokenProvider`（内置 `RequestBearerTokenProvider`、`ClientCredentialsTokenProvider`）与 `ServiceTokenFeignInterceptor`，存在 `ServiceTokenProvider` Bean 时由 `ChaosCloudAutoConfiguration` 自动挂载到 Feign 与 `ServiceRestClients`；
- **服务级熔断、并发舱壁与超时预算**：基于 `chaos-core` `ResilienceRegistry` / `SlidingWindowCircuitBreaker` / `SemaphoreBulkhead` 分别提供独立的 `feign`（`ChaosResilientFeignClient`，按 Feign 服务名隔离）与 `http-client`（`ResilientHttpRequestInterceptor`，按 `host[:port]` 隔离）保护注册表，支持 `chaos.resilience.services.<name>.*` 按服务覆盖，仅将 `5xx`、传输 `IOException` 与超时计入失败率，不误伤 `4xx` 业务拒绝。

## 依赖方式

通过 `chaos-cloud-starter` 自动引入：

```xml
<dependency>
    <groupId>com.chaos</groupId>
    <artifactId>chaos-cloud-starter</artifactId>
</dependency>
```

只使用无 Feign 的 `ServiceHttpClients` / `ServiceRestClients` 时也可直接依赖 `com.chaos:chaos-http-client`（`feign-core` 与 `spring-cloud-starter-openfeign` 为可选依赖）。

## 配置

由 `ChaosCloudAutoConfiguration`（`chaos.cloud.*`）统一装配：

```yaml
chaos:
  cloud:
    feign:
      # 是否自动解包下游 Result<T> / ApiResult<T> 响应并在非成功码时抛出 BizException
      unwrap-result: true
  resilience:
    enabled: true
    failure-rate-threshold-pct: 50
    sliding-window-size: 20
    minimum-number-of-calls: 10
    wait-duration-in-open-state: 15s
    permitted-number-of-calls-in-half-open-state: 5
    max-concurrent-calls: 0
    # 按目标服务名（Feign 客户端名）或 host[:port] 单独覆盖弹性参数
    services:
      order-service:
        max-concurrent-calls: 100
        call-timeout: 2s
```

## 示例

1. 使用自动装配的 `ServiceRestClients` 构建 `RestClient` 或 `@HttpExchange` 声明式客户端（自动拆包 `ApiResult<T>`）：

```java
public interface OrderExchangeClient {
    @GetExchange("/api/orders/detail")
    OrderDTO getDetail(@RequestParam("orderId") Long orderId);
}

// 创建声明式代理（连接超时 2s，读取超时 5s）
OrderExchangeClient client = serviceRestClients.createProxy(
        OrderExchangeClient.class, "http://order-service:8081", 2_000, 5_000);
OrderDTO dto = client.getDetail(10001L);

// 若接口显式返回 ApiResult<OrderDTO>，也可通过 unwrap 统一核验并提取 data：
OrderDTO unwrapped = serviceRestClients.unwrap(apiResult);
```

2. 使用 `ServiceHttpClients` 获取受限 `RestClient`（按超时组合缓存复用；4xx/5xx 错误体最多读取 64 KiB）：

```java
RestClient restClient = serviceHttpClients.forTimeouts(2_000, 5_000);
```

3. 使用 OpenFeign 调用跨服务 `*-api` 契约（参考 [chaos-examples](chaos-examples.md)）：业务启动类显式标注 `@EnableFeignClients`，下游返回 `Result<OrderDTO>` 时由 `ChaosFeignResultDecoder` 自动解包。

## 扩展点

- 注册自定义 `ServiceErrorTranslator` Bean 覆盖默认下游错误翻译逻辑（同时作用于 Feign 与 `ServiceRestClients`）；
- 通过 `chaos.cloud.service-token.mode` 选择服务令牌：`relay` 透传当前用户令牌，`client-credentials` 以本服务身份申请（需 `auth-server-url`、`client-id`、`client-secret`，可选 `scope`），默认 `none` 不附加；
- 需要自定义时注册 `ServiceTokenProvider` Bean（例如 `RequestBearerTokenProvider` 透传当前用户令牌，或 `ClientCredentialsTokenProvider` 申请服务级 `client_credentials` 令牌）后，自动装配会自动启用 `ServiceTokenFeignInterceptor` 并注入 `ServiceRestClients`；
- 关闭 `chaos.cloud.feign.unwrap-result=false` 时回退到原生 JSON 解码。

## 注意事项

- **身份请求头只发给内网服务**（4.4.0 起）：`ServiceRestClients` 创建的客户端与 `ServiceHttpClient` 始终透传链路请求头，但从当前请求上下文带出的 `X-User-Id`、`X-Tenant-Id` 只发给内网目标，避免把用户和租户标识泄露给第三方地址。内网目标指：不含 `.` 的主机名（注册中心服务名、Kubernetes / Compose 服务名、`localhost`）、`.svc` / `.svc.cluster.local` 域名、回环与私有网段 IP，以及 `chaos.cloud.feign.identity-header-hosts` 登记的主机（与 Feign 共用；以 `.` 开头表示域名后缀）。内部服务使用完整域名（如 `iam.corp.example.com`）时需要登记，否则对端收不到租户与用户；自行 `new ServiceRestClients(...)` 的代码用 `setIdentityHeaderTargets(IdentityHeaderTargets.withHosts(...))`，`ServiceHttpClient` 子类在构造器里调用同名方法。`ServiceHttpClient` 方法参数里显式传入的 `tenant`、`operator` 不受影响。
- **服务间调用的推荐路径**：统一走声明式契约——被调方在 `*-api` 模块用 `@FeignClient` 声明接口，调用方引入 `chaos-cloud-starter` 后直接注入。框架已为 Feign 装好 `Result` 解包（`ChaosFeignResultDecoder`）、错误码还原（`ChaosFeignErrorDecoder`）、trace 透传和服务令牌（`ServiceTokenFeignInterceptor`）。其余入口只在以下场景使用，同一个服务内不要混用：
  - 调用没有 `*-api` 契约的内部服务或第三方 HTTP 接口：用 `ServiceHttpClients` 创建的 `ServiceHttpClient`；
  - WebFlux 服务：用 `chaos-cloud-reactive-starter` 的 `@LoadBalanced WebClient`；
  - `ServiceRestClients` 和 `ServiceExchangeClientFactory`（`@HttpExchange`）是底层构件，新代码不要直接使用。
- `ChaosCloudAutoConfiguration` 不声明无参 `@EnableFeignClients`（避免错误扫描自动装配包），由业务启动类自行声明。
- `ServiceHttpClient` 对普通 `POST` 请求不会在网络故障时盲目自动重放（仅 `GET` 允许安全重试一次），避免对未验证幂等契约的下游造成重复写入。
- 断路器打开或舱壁满载时分别抛出 `CircuitBreakerOpenException`（503）与 `BulkheadFullException`（429），并分别按 `source=feign` 或 `source=http-client` 上报 `chaos.resilience.calls` 与 `chaos.resilience.state.transitions` 指标。
