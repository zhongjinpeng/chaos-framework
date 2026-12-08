# chaos-tracing

Chaos Framework 的 Python 链路上下文与全链路透传包，版本与框架保持 `1.0.0`，内置 PEP 561 `py.typed` 完整内联类型标注（通过 `mypy --strict` 校验）。

## 安装

核心包零第三方运行时依赖（适用于纯 HTTP / ASGI / WSGI / 后台任务与结构化日志）：

```bash
pip install chaos-tracing
```

需要 gRPC 服务端或客户端拦截器时安装可选 `grpc` 依赖：

```bash
pip install "chaos-tracing[grpc]"
```

## 核心约定

- 整条调用链继承同一个 `TraceId`（W3C `traceparent` 兼容）。
- 每个服务端入口始终创建新的本地 `SpanId`，上游 `SpanId` 从 `traceparent` 解析为 `parent_span_id`。
- 出站调用（HTTP / gRPC）每次生成独立的客户端传播 `SpanId`，并自动透传 `traceparent`、`tracestate`、`baggage`、`x-request-id`、`x-tenant-id`、`x-user-id` 与 `x-gray-tag`。
- 服务端响应只回写 `x-request-id`（HTTP 同时回写 `x-trace-id`），不向外部暴露内部 `SpanId` 和 W3C 传播头。

## HTTP 接入（FastAPI / Starlette / Flask / Django）

Java 侧在 Web、网关、Feign、`RestClient`、`WebClient`、MQ 上全链路透传 trace，Python 服务挂在 Chaos 网关之后加上中间件即可接入同一条链路：

```python
# ASGI（FastAPI / Starlette）
from fastapi import FastAPI
from chaos_tracing import TraceContextASGIMiddleware

app = FastAPI()
app.add_middleware(TraceContextASGIMiddleware)
```

```python
# WSGI（Flask / Django）
from flask import Flask
from chaos_tracing import TraceContextWSGIMiddleware

app = Flask(__name__)
app.wsgi_app = TraceContextWSGIMiddleware(app.wsgi_app)
```

中间件会解析入站 `traceparent`、`baggage` 与 `x-tenant-id` / `x-user-id` / `x-gray-tag`（缺失时自动新建 TraceId/SpanId），在整个请求（含流式响应 / SSE）期间绑定到 `contextvars` 与 `RequestTiming`。

调用下游 HTTP 服务（或无入站上下文的后台任务）时自动传播或创建 trace：

```python
import httpx
from chaos_tracing import async_httpx_request_hook, build_outgoing_headers

httpx.get("http://order-service/api/orders/list", headers=build_outgoing_headers())
client = httpx.AsyncClient(event_hooks={"request": [async_httpx_request_hook]})
```

## gRPC 服务端与客户端拦截器（`chaos-tracing[grpc]`）

服务端拦截器 `GrpcServerTraceInterceptor` 为每个入站 RPC 创建独立本地 Span，并按需合并 `x-request-id` 到 initial metadata：

```python
import grpc
from chaos_tracing import GrpcServerTraceInterceptor

server = grpc.aio.server(interceptors=[GrpcServerTraceInterceptor()])
```

应用已有日志上下文时，可以使用绑定钩子：

```python
from chaos_tracing import GrpcServerTraceInterceptor

interceptor = GrpcServerTraceInterceptor(
    bind_context=lambda context: bind_log_context(
        request_id=context.request_id,
        trace_id=context.trace_id,
        span_id=context.span_id,
    ),
    reset_context=unbind_log_context,
)
```

客户端拦截器 `GrpcClientTraceInterceptor` 自动从当前 `contextvars` 读取 `TraceContext`，生成新的客户端出站 `SpanId` 并注入 `traceparent`、`baggage`、租户/用户/灰度 metadata（支持同步与 `grpc.aio` 异步通道，覆盖 unary 与 streaming 四种 RPC 模式）：

```python
import grpc
from chaos_tracing import GrpcClientTraceInterceptor

channel = grpc.aio.insecure_channel(
    "order-service:9091",
    interceptors=[GrpcClientTraceInterceptor()],
)
```

## 结构化 W3C `baggage` API

与 Java `com.chaos.trace.TraceBaggage` 对齐，支持将 W3C `baggage` 请求头解析为不可变键值映射、读取/追加轻量跨服务业务属性并重新格式化为合规请求头（自动剔除控制字符、非法键名与超长条目；严禁放入鉴权 token、手机号、证件号等敏感信息）：

```python
from chaos_tracing import current_trace_context, parse_baggage, format_baggage

ctx = current_trace_context()
entries = parse_baggage(ctx.baggage if ctx else "")
header_value = format_baggage({**entries, "channel": "miniapp", "experiment": "checkout-v2"})
```

`TraceContext` 同样提供结构化 `baggage` 访问与更新辅助能力，随 `build_outgoing_headers()` / `build_outgoing_metadata()` / `GrpcClientTraceInterceptor` 自动向下游传播。

## 结构化日志接入

标准库结构化日志过滤器对齐 Java `logback-json.xml` 的 `traceId`、`spanId`、`tenantId`、`userId`、`grayTag` 字段：

```python
import logging
from chaos_tracing import TraceContextLoggingFilter

logging.getLogger().addFilter(TraceContextLoggingFilter())
```

## 安全与兼容约定

- `x-trace-id`、`x-request-id`、`x-correlation-id` 来自不可信调用方，只接受 `[A-Za-z0-9_-]{1,64}`，非法值视为缺失并重新生成，防止日志注入和响应 metadata 注入。
- `x-tenant-id`、`x-user-id`、`x-gray-tag` 严格按 `[A-Za-z0-9_.:@-]{1,128}`（与 Java `ContextIdentifiers` 一致）清洗。
- `tracestate`、`baggage` 会移除控制字符，超过 8192 字符直接丢弃；结构化 `baggage` 单值限制在 256 字符以内且禁止包含 `,` / `;` 控制分隔符。
- 更高版本的 `traceparent`（例如 `01-...-extra`）按 W3C 规范取前 4 段解析，`ff` 版本视为非法。
- `x-request-id` 通过 initial metadata 返回：若业务 handler 自己调用 `send_initial_metadata`，拦截器会把 request id 合并进同一次发送；否则在首个响应前补发。

## 开发与测试

```bash
pip install -e ".[grpc,test,lint]"
ruff check src tests
mypy src tests
pytest
```

`pyproject.toml` 已配置 `pythonpath = ["src"]`，测试始终针对源码运行，不会被旧的安装包遮蔽。

## 版本对应

包版本与 Java 框架版本保持一致（当前 `1.0.0`），由 CI 的 `scripts/check-python-version.py` 校验。
