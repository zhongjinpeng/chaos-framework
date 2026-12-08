# chaos-cloud（OpenFeign、RestClient 与全链路灰度负载均衡）

> 仓库中不存在 `chaos-feign` 模块。服务间受限 HTTP 客户端、`ServiceRestClients` 与 OpenFeign `Result` 解包/错误翻译位于 [chaos-http-client](chaos-http-client.md)，Trace 透传拦截器 `TraceFeignRequestInterceptor` 与灰度负载均衡 `GrayTagServiceInstanceListSupplier` 位于 [chaos-trace](chaos-trace.md)，由 `ChaosCloudAutoConfiguration` 与 `ChaosLoadBalancerAutoConfiguration` 统一装配；
> Servlet 服务通过 `chaos-cloud-starter` 引入；响应式服务使用 `chaos-cloud-reactive-starter`（不带 OpenFeign）。

## 职责

- **受治理 HTTP / Spring 6 `RestClient` 工厂**：`ServiceHttpClients`（`RestTemplate`）与自动装配的 `ServiceRestClients`（Spring 6 `RestClient` 及 `@HttpExchange` 声明式接口代理），内置 SSRF 地址校验、禁止自动重定向、全链路请求头透传、可选服务间 Bearer 令牌注入，以及与 OpenFeign 一致的 `ApiResult` 自动拆包和 `ServiceErrorTranslator` 异常翻译；
- **OpenFeign 全链路适配**：`TraceFeignRequestInterceptor` 自动透传 W3C Trace Context（`traceparent`、`tracestate`、`baggage`）、`X-Tenant-Id`、`X-User-Id`、`X-Gray-Tag`；`ChaosFeignResultDecoder` 与 `ChaosFeignErrorDecoder` 自动解包下游统一 `Result<T>` 响应并翻译业务/远端错误码；存在 `ServiceTokenProvider` Bean 时自动注册 `ServiceTokenFeignInterceptor`；
- **服务级熔断、并发舱壁与超时预算**：分离维护 `feign` 与 `http-client` 两个独立 `ResilienceRegistry`，支持通过 `chaos.cloud.resilience.services.<serviceName>.*` 按目标服务名（或 `host[:port]`）覆盖断路器阈值、并发上限与 `call-timeout`；
- **全链路灰度实例优先负载均衡**：`ChaosLoadBalancerAutoConfiguration` 自动为 Spring Cloud LoadBalancer 织入 `GrayTagServiceInstanceListSupplier`（`chaos.cloud.gray.*`），按 Nacos 实例元数据（默认 `chaos.gray`）优先路由灰度节点并在目标服务无灰度节点时平滑回退基线节点。

## 依赖方式

引入 `chaos-cloud-starter`：

```xml
<dependency>
    <groupId>com.chaos</groupId>
    <artifactId>chaos-cloud-starter</artifactId>
</dependency>
```

## 配置

由业务启动类自行声明 `@EnableFeignClients`，`ChaosCloudAutoConfiguration` 与 `ChaosLoadBalancerAutoConfiguration` 根据 `chaos.cloud.*` 自动装配：

```yaml
chaos:
  cloud:
    feign:
      # 自动解包下游 Result/ApiResult 信封，业务失败码翻译为 BizException
      unwrap-result: true
    gray:
      # 启用基于 X-Gray-Tag 与 RequestContext#grayTag() 的灰度实例优先选路
      enabled: true
      # 留空时默认沿用 NacosConventions#grayMetadataKey()（即 chaos.gray）
      metadata-key: chaos.gray
    resilience:
      enabled: true
      failure-rate-threshold-pct: 50
      sliding-window-size: 20
      minimum-number-of-calls: 10
      wait-duration-in-open-state: 15s
      permitted-number-of-calls-in-half-open-state: 5
      max-concurrent-calls: 0
      # 按目标服务名（Feign 客户端名）或 host[:port] 精细覆盖弹性规则
      services:
        order-service:
          failure-rate-threshold-pct: 40
          max-concurrent-calls: 150
          call-timeout: 2s
        payment-gateway.internal:8443:
          max-concurrent-calls: 50
          call-timeout: 5s
```

Nacos 灰度实例注册元数据示例（金丝雀节点配置，基线节点不配该项）：

```yaml
spring:
  cloud:
    nacos:
      discovery:
        metadata:
          chaos.gray: canary
```

## 示例

```java
// 1. OpenFeign 调用：在启动类声明 @EnableFeignClients(basePackages = "com.acme.order.api") 后直接注入契约接口
OrderDTO order = orderApiClient.getDetail(orderId);

// 2. Spring 6 声明式 @HttpExchange 或编程式 RestClient（无需 OpenFeign，同样具备链路透传、熔断与 ApiResult 自动拆包）：
InventoryExchangeClient inventoryClient = serviceRestClients.createProxy(
        InventoryExchangeClient.class, "http://inventory-service:8082", 2_000, 5_000);

RestClient restClient = serviceRestClients.createRestClient(
        "http://promotion-service:8084", 2_000, 5_000);
CouponVO coupon = restClient.get()
        .uri("/api/coupons/detail?code={code}", couponCode)
        .retrieve()
        .body(CouponVO.class);
```

## 全链路灰度选路策略

1. **流量带灰度标签（如 `X-Gray-Tag: canary`）**：`GrayTagServiceInstanceListSupplier` 优先筛选实例元数据 `chaos.gray=canary` 的节点；若目标下游服务未部署 `canary` 灰度实例，**平滑回退至无 `chaos.gray` 元数据的基线实例**（无需整条调用链所有微服务同步拉起全套灰度副本）。
2. **常规基线流量（无灰度标签）**：优先路由至无 `chaos.gray` 元数据的基线实例，防止正常生产流量误入金丝雀灰度节点。

## 扩展点

- 注册自定义 `ServiceErrorTranslator` 或 `ServiceTokenProvider`（如 `RequestBearerTokenProvider`、`ClientCredentialsTokenProvider`）Bean 即可同时作用于 OpenFeign 与 `ServiceRestClients`。
- 通过 `TraceHeaders.outgoing()` 构建出站请求头，每次出站调用都会创建新的客户端 `spanId` 并透传 `traceId`、`tenantId`、`userId`、`grayTag`。

## 注意事项

- 更多客户端底层行为与边界见 [chaos-http-client](chaos-http-client.md)。
- Feign 与 `ServiceRestClients` 负责请求头透传、弹性保护与信封拆包，分布式追踪平台 Span 上报可叠加 Micrometer Tracing / OpenTelemetry Java Agent。
