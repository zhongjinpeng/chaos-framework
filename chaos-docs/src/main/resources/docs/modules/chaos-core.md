# chaos-core

## 职责

> 相关能力：[字典与枚举翻译](../capabilities/dictionary.md)（`core.dict`）· [功能开关与灰度](../capabilities/feature-flags.md)（`core.feature`）· [服务端推送](../capabilities/server-push.md)（`core.push` 转发与票据 SPI）· [业务单号](../capabilities/business-number.md)（`core.number`）· [错误文案国际化](../capabilities/i18n.md)（`com/chaos/core/i18n/messages/` 内置中英文双语资源包）· [治理指标](../capabilities/metrics.md)（`ChaosMeterNames` 29 项指标名契约）

基础常量、请求上下文、统一上下文传播、统一结果与分页契约、统一异常和错误码、幂等与分布式锁/限流/熔断舱壁内核、IP/CIDR 可信代理解析工具。

## 依赖方式

直接依赖，通常由其他 starter 间接引入。

```xml
<dependency>
    <groupId>com.chaos</groupId>
    <artifactId>chaos-core</artifactId>
</dependency>
```

## 配置

无。

## 请求上下文与标识符校验

`RequestContextSnapshot` 在构造时对 `tenantId`、`userId`、`grayTag` 执行白名单校验（`ContextIdentifiers`）：

- 允许字符：字母、数字以及 `_ - . : @`，长度 1~128；
- 非法值（引号、空白、换行、中文、超长等）统一规范化为空字符串，并记录一条不含原文的 WARN 日志。

该校验是所有入口（HTTP 请求头、MQ 消息头、认证结果、业务代码 `RequestContext.setTenantId`）的统一闸门，
下游 MyBatis 租户 SQL 改写、MDC、出站请求头拿到的值不可能包含 SQL/日志/响应头注入字符。
白名单刻意不可配置，业务如需其他格式，应在认证层映射为内部 ID。

## 上下文传播

```java
ContextSnapshot snapshot = ContextPropagation.capture();
executor.execute(ContextPropagation.wrap(task));

// 请求边界结束时兜底清理所有注册的 ThreadLocal
ContextPropagation.clearAll();
```

- `ContextAccessor#clear()`：请求结束时的清理钩子，默认等价于恢复空快照；
- 捕获时基于同一份访问器数组，避免并发注册导致数组越界；
- 恢复过程中某个访问器失败时，已恢复的作用域会被逆序关闭，不残留半份上下文。

## 幂等契约

- `IdempotentKeyContext` 包含 `tenantId`、`userId` 维度；`DefaultIdempotentKeyGenerator` 生成 `idem:{method}:{path}:t={tenant}:u={user}:{key}`（可选追加请求查询参数与请求体 SHA-256 摘要），缺少 key 时返回空字符串，不再用 traceId 兜底。
- **持有者令牌安全释放（`acquire` / `release`）**：`IdempotentRepository` 新增 `acquire(key, ttl)`（成功占锁返回 `Optional<String> ownerToken`）与 `release(key, ownerToken)`（带默认回退实现，旧实现无需修改）；`InMemoryIdempotentRepository` 与 `RedissonIdempotentRepository` 按持有者令牌执行原子“比较后删除”，彻底避免 HTTP 请求或 MQ 消费失败释放占位时误删其他并发请求已重新获取的占位。
- `InMemoryIdempotentRepository` 容量满时淘汰最早写入的 key，过期清理摊销执行，不再每次全量扫描。
- `IdempotentRecordStore` / `IdempotentRecord` 保存首次响应快照（含状态码、多值响应头与响应体），供重复请求回放（见 [幂等能力文档](../capabilities/idempotency.md)）。与 `IdempotentRepository` 分工：仓储回答“key 是否被占用”，快照存储回答“第一次的结果是什么”，拆开是为了让只需拒绝重复的调用方（如 MQ 消费幂等）不必承担存储响应体的成本。
- `IdempotentRecordCodec` 定义唯一的快照线格式（带版本号的单行文本，无序列化框架依赖），所有 `IdempotentRecordStore` 实现共用；解不出来时返回 `null`，调用方按“没有快照”处理。

## 网络工具

```java
CidrMatcher trusted = CidrMatcher.of(List.of("10.0.0.0/8", "fd00::/8"));
trusted.matches("10.1.2.3"); // true
```

只接受字面量 IP，不做 DNS 解析；配置非法时启动期抛出 `IllegalArgumentException`。

## 错误码

成功码保留字符串 `"0"`；所有内置失败码使用 `COMMON_*`，与 HTTP 状态独立。业务码（例如 `IAM_USER_NOT_FOUND`）由应用定义，不能把响应体 code 当成 HTTP 状态解析。

| 响应体 code | HTTP |
| --- | --- |
| COMMON_BAD_REQUEST | 400 |
| COMMON_UNAUTHORIZED | 401 |
| COMMON_FORBIDDEN | 403 |
| COMMON_NOT_FOUND | 404 |
| COMMON_METHOD_NOT_ALLOWED | 405 |
| COMMON_CONFLICT | 409 |
| COMMON_IDEMPOTENT_REJECTED | 409 |
| COMMON_UNSUPPORTED_MEDIA_TYPE | 415 |
| COMMON_TOO_MANY_REQUESTS | 429 |
| COMMON_INTERNAL_ERROR | 500 |
| COMMON_SERVICE_UNAVAILABLE | 503 |

`CONFLICT` 表示数据冲突，`IDEMPOTENT_REJECTED` 表示重复请求，不能共用响应码。Servlet、Gateway、租户及 JWT 撤销过滤器遵循同一枚举；国际化消息 key 保持不变。

这是对旧数字失败码的响应契约变更：客户端先支持 `COMMON_*` 再升级服务，或协调同时升级。成功码、业务码、HTTP 状态及 OAuth2 的 `error` 协议字段保持原语义。不同环境须使用同一版本的框架构件，正式发布不得覆盖既有发布版本。

```java
throw new BizException(CommonErrorCode.BAD_REQUEST, "invalid input");
```

## 分页契约

`PageQuery` / `PageResult`（`com.chaos.core.result`）与 `ApiResult` 同属通用结果契约，DDD 与传统分层服务、`*-api` 契约模块共用。

```java
PageResult<OrderDTO> page = new PageResult<>(records, total, query.pageNo(), query.pageSize());
long offset = query.offset();
```

`PageQuery` 会规范化分页参数：

| 参数 | 规则 |
| --- | --- |
| `pageNo` | 小于 1 取 1，大于 `MAX_PAGE_NO`（10000）截断 |
| `pageSize` | 小于等于 0 取 20，大于 `MAX_PAGE_SIZE`（500）截断 |

限制页码是为了防止 `pageNo=100000000` 这类深分页让数据库扫描并丢弃海量行。需要遍历全量数据时使用按主键 seek 的游标分页。

## 注意事项

- 本模块不得依赖 Spring、Servlet 或任何基础设施 SDK（架构测试强制）。
- 新增公共 API 后同步更新本手册和 architecture.md。

## 有界 I/O 与导入结果

`BoundedStreams.read(input, maxBytes, exceeded)` 最多读取上限加一个探测字节，超限抛出调用方提供的运行时异常；不关闭调用方的流，空内容合法。上限限定在可分配字节数组范围内，I/O 错误原样传播。

`ZipArchives.inspect` 校验解压总量、条目数和压缩比；Path 输入由方法打开并关闭，byte[] 输入暂存为临时 ZIP 并清理。路径检查使用 ZIP 中心目录，以兼容 ZIP64。限额逐调用传入，不修改 JVM 全局 POI 设置。

`ImportOutcome.allSucceeded(total)` 与 `rolledBack(result)` 表达最终导入结果。后者成功数为 0，保留实际错误行数和错误文件；调用方必须自行标记或执行事务回滚，工厂方法没有事务副作用。
