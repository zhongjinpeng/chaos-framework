# chaos-trace

## 职责

TraceId/SpanId 创建、MDC 桥接、W3C Trace Context 兼容和出站 Header 传播。源码目录为 `chaos-trace`，对外 artifactId 为 `chaos-trace`。

## 指标约定

原先独立的 `chaos-monitor` 已并入 `chaos-trace`：
包 `com.chaos.monitor` 更名为 `com.chaos.trace.monitor`。

| 类型 | 说明 |
| --- | --- |
| `MicrometerChaosMetrics` | `ChaosMetrics` 的 Micrometer 实现；指标名称常量在 `chaos-core` 的 `ChaosMeterNames` |
| `ChaosObservationFilter` | Micrometer Observation 过滤器，为观测数据补充 `framework=chaos` 低基数标签，可选补充 tenant 标签 |

`micrometer-observation` 在本模块中是 optional 依赖：只有引入 Micrometer（通常经 `chaos-application-starter` 或 Actuator）的应用才会加载
`trace.monitor` 包，纯 trace 传播场景不会被迫带上 Micrometer。Prometheus 端点需要显式暴露：

```yaml
management:
  endpoints:
    web:
      exposure:
        include: health,info,prometheus,metrics
```

## 依赖方式

通过 chaos-web-starter、chaos-cloud-starter（OpenFeign 透传）或 chaos-gateway-starter 引入。

```xml
<dependency>
    <groupId>com.chaos</groupId>
    <artifactId>chaos-trace</artifactId>
</dependency>
```

如果是业务应用，优先使用对应 starter；如果是 domain/application 纯接口依赖，才直接依赖功能模块。

## 配置

chaos.web.trace-enabled=true。

`chaos-trace` 本身不强制依赖 OpenTelemetry SDK，`trace.monitor` 包提供 Micrometer Observation 过滤器，Web、WebFlux、Gateway、Feign、`RestClient`、`WebClient` 和 MQ 统一透传：

```text
X-Trace-Id
X-Span-Id
traceparent
tracestate
baggage
X-User-Id
X-Tenant-Id
X-Gray-Tag
```

W3C 头用于兼容 OpenTelemetry、Micrometer Observation 和 SkyWalking agent。Legacy `X-Trace-Id` / `X-Span-Id` 用于兼容企业内部旧系统；`X-Gray-Tag` 用于全链路灰度流量染色，并同步写入 SLF4J MDC `grayTag` 字段与 `RequestContext#grayTag()`。

### 全链路灰度负载均衡（`GrayTagServiceInstanceListSupplier`）

`com.chaos.trace.loadbalancer.GrayTagServiceInstanceListSupplier`（`spring-cloud-loadbalancer` 为 optional 依赖，由 `ChaosLoadBalancerAutoConfiguration` 按 `chaos.cloud.gray.*` 自动装配）在客户端负载均衡选路时读取出站请求头 `X-Gray-Tag` 或 `RequestContext.grayTag()`：

- **灰度请求**：优先匹配服务实例元数据 `chaos.gray=<tag>` 的灰度节点；若下游服务未部署对应灰度节点，自动平滑回退到无灰度元数据的基线节点；
- **普通请求**：优先选择无 `chaos.gray` 元数据的基线节点，避免基线流量误入灰度实例。
- 完整网关染色与服务发现配置见 [chaos-cloud](chaos-cloud.md) 与 [chaos-gateway](chaos-gateway.md)。

## 示例

```java
TraceHeaders.outgoing().forEach(template::header);
```

Servlet 入口解析 W3C traceparent：

```java
TraceContext.startServer(
        request.getHeader(ChaosHeaders.TRACE_ID),
        request.getHeader(ChaosHeaders.TRACEPARENT),
        request.getHeader(ChaosHeaders.TRACESTATE),
        request.getHeader(ChaosHeaders.BAGGAGE),
        request.getHeader(ChaosHeaders.TENANT_ID),
        request.getHeader(ChaosHeaders.USER_ID),
        appName
);
```

`startServer` 只继承上游 TraceId、采样标志、tracestate 和 baggage，并始终为当前服务生成新的
SpanId。上游 SpanId 只作为 `traceparent` 中的父 Span 使用，不能复用为当前服务 SpanId。
Gateway 对内继续传播 W3C/legacy 链路头，对浏览器响应只输出单个 `X-Trace-Id`，不会暴露
`X-Span-Id`、`traceparent`、`tracestate` 或 `baggage`。

构建 baggage：

```java
String baggage = TraceBaggage.of(Map.of("tenant", "acme", "gray", "beta")).headerValue();
```

异步任务传播当前上下文：

```java
Runnable task = TraceContext.wrap(() -> {
    // 这里可以读取提交线程捕获到的 traceId、tenantId、userId 和 MDC。
    String traceId = TraceContext.traceId();
});
executor.execute(task);
```

临时恢复上下文并自动回滚：

```java
TraceContextSnapshot snapshot = TraceContext.capture();

try (TraceContext.Scope ignored = TraceContext.restore(snapshot)) {
    // 当前线程临时使用 snapshot 中的上下文。
}
```

MQ 消息发布时可合并当前 trace：

```java
MessageEnvelope<OrderCreated> envelope = new MessageEnvelope<>(
        messageId,
        "order.created",
        "created",
        payload,
        Map.of(),
        Instant.now()
).withTraceHeaders();
```

## 接入监控与链路系统

Prometheus 抓取各服务内部管理端口（生产环境统一拆分 `management.server.port: 9090`，不经外部 Ingress 暴露，Kubernetes 集群由 `deploy/k8s/servicemonitor.yaml` 自动发现采集）的 `/actuator/prometheus`：

```yaml
scrape_configs:
  - job_name: chaos-services
    metrics_path: /actuator/prometheus
    static_configs:
      - targets:
          - 'example-auth-server:9090'
          - 'example-gateway:9090'
          - 'example-order-service:9090'
          - 'example-mall-service:9090'
          - 'example-crm-service:9090'
```

SkyWalking 以 Java agent 方式采集 span，框架的 MDC 字段继续用于日志检索：

```bash
java -javaagent:/opt/skywalking/agent/skywalking-agent.jar \
  -Dskywalking.agent.service_name=example-order-service \
  -Dskywalking.collector.backend_service=skywalking-oap:11800 \
  -jar order-server.jar
```

使用 OpenTelemetry 时，引入 `micrometer-tracing-bridge-otel` 与 `opentelemetry-exporter-otlp`，按
[addons/observability.yml](../templates/addons/observability.yml) 配置 OTLP 导出地址、采样率与 W3C 传播。
`chaos-web` 检测到 Micrometer `Tracer` 时直接沿用其当前 span 的 ID，日志 MDC 中的 traceId 与链路系统中的一致。

仓库 `deploy/observability/` 提供：

| 文件 | 内容 |
| --- | --- |
| `grafana/chaos-overview.json` | 服务总览看板：QPS、5xx、P99、限流、熔断、幂等与锁、outbox 积压与派发、Saga、流程引擎、缓存命中率、认证与租户拒绝、内省缓存、审计、文件任务、通知、单号、SSE 连接与推送丢弃、慢 SQL、JVM |
| `prometheus/chaos-alerts.yml` | 告警规则：5xx 比例、限流 fail-open / fail-closed、鉴权前 IP 限流、断路器与舱壁、慢 SQL、outbox 积压、批次放回与死信、Saga 转人工与恢复出错、状态机动作异常、缓存与内省缓存命中率、鉴权依赖不可用（503）、撤销检查降级放行、认证失败、租户拒绝、审计丢失、幂等快照异常、单号失败、文件任务异常 / 拒绝 / 中断、通知失败率、SSE 连接写出超时 |

看板按 Prometheus 的 `job` 标签筛选服务，导入时选择 Prometheus 数据源；P99 面板需要开启
`management.metrics.distribution.percentiles-histogram.http.server.requests=true`。告警阈值是示例值，按业务量调整后再上线。

## 扩展点

- 优先注册 Spring Bean 覆盖默认实现。
- 不在业务代码中依赖 autoconfigure 类。
- 不跨层调用 infra 实现，domain/application 只依赖接口。
- 使用 OpenTelemetry Java agent 时，框架保留 W3C header，agent 可继续采集真实 span。
- 使用 SkyWalking Java agent 时，框架 MDC 字段继续用于日志检索，分布式 span 仍由 agent 采集。

## 注意事项

- 保持模块职责单一，避免把无关能力塞入当前模块。
- 新增公共 API 后同步更新本手册和 architecture.md。
- `baggage` 只能放低敏上下文，例如租户编码、灰度标签、区域标识；禁止放 token、手机号、身份证号、邮箱、密码和验证码。
- `traceparent` 不合法时会回退到 legacy `X-Trace-Id`，仍为空则自动生成新 traceId。
- legacy `X-Trace-Id`/`X-Span-Id` 只接受 `[A-Za-z0-9_-]{1,64}`，非法值丢弃并重新生成，防止响应头拆分和日志注入。
- 更高版本的 `traceparent`（如 `01-...-extra`）按 W3C 前向兼容规则取前 4 段解析；`ff` 版本和版本 `00` 的多余字段视为非法。
- `tracestate`、`baggage` 会移除控制字符，超过 8192 字符直接丢弃。
- `TraceContext.start` 写入 MDC 的租户、用户取自已校验的 `RequestContextSnapshot`，不再直接使用调用方原始入参。
- 引入 Micrometer Tracing 时可以调用 `TraceContext.adopt(W3cTraceContext, ...)` 沿用外部 span；chaos-web 已自动处理。
- `ContextPropagation.clearAll()` 清理 trace 时只移除框架 MDC 字段，保留业务自定义 MDC。
- 出站调用会创建新的 spanId，并保持相同 traceId。
- 在线程池、`@Async` 或手工异步任务中应使用 `TraceContext.wrap` 或 `chaos-application-starter` 自动注册的 `TaskDecorator`，避免依赖 `InheritableThreadLocal`。
