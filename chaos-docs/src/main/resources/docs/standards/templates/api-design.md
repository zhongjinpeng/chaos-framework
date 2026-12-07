# <服务名> 接口设计

| 项 | 内容 |
| --- | --- |
| 服务 | `<spring.application.name>` |
| 状态 | 草稿 |
| 负责人 | <姓名> |
| 评审人 | <姓名> |
| 最后更新 | <YYYY-MM-DD> |
| 关联 | <服务设计> |

## 1. 通用约定

- 响应由框架统一包装：`{ "code", "message", "data", "traceId", "timestamp" }`，`code` 为 `"0"` 表示成功。
- 分页返回 `PageResult<T>`，每页条数上限 100。
- 路径为 `/api/{资源}/{动作}`，不使用路径参数；只用 `GET`（查询，参数不超过 3 个）与 `POST`（写操作及多参数查询）。
- 写接口需携带 `Idempotency-Key` 请求头。
- 跨服务契约模块：`<order-api>`（`<OrderApiClient>`）。

## 2. 接口清单

| 方法 | 路径 | 说明 | 鉴权动作 | 幂等 | 限流 | 跨服务契约 |
| --- | --- | --- | --- | --- | --- | --- |
| `POST` | `/api/orders/create` | 创建订单 | `order:create` | 是 | — | `OrderApiClient#createOrder` |
| `GET` | `/api/orders/detail?orderNo=` | 按订单号查询 | `order:read` | — | — | `OrderApiClient#getByOrderNo` |
| `POST` | `/api/orders/pay` | 支付订单（请求体 `IdRequest`） | `order:pay` | 是 | — | — |

## 3. 接口详情

### 3.1 创建订单 `POST /api/orders/create`

请求体 `<CreateOrderRequest>`：

| 字段 | 类型 | 必填 | 校验 | 说明 |
| --- | --- | --- | --- | --- |
| `orderNo` | `String` | 是 | `@NotBlank`、`@Size(max = 64)` | 订单编号，业务唯一 |
| `amount` | `BigDecimal` | 是 | `@Positive` | 订单金额，单位：元 |

响应 `data`（`<OrderResponse>`）：

| 字段 | 类型 | 脱敏 | 说明 |
| --- | --- | --- | --- |
| `id` | `Long` | — | 订单主键 |
| `status` | `String` | — | 取值见 `OrderDTO.STATUS_*` |

可能的错误码：`ORDER_AMOUNT_INVALID`、`COMMON_IDEMPOTENT_REJECTED`、`COMMON_FORBIDDEN`。

## 4. 错误码

与错误码枚举 `<OrderErrorCode>` 保持一致。命名为 `{服务前缀}_{语义}`，HTTP 状态由语义后缀决定。

| 错误码 | HTTP | 产生原因 | 可重试 | 调用方处理 | 告警 |
| --- | --- | --- | --- | --- | --- |
| `ORDER_AMOUNT_INVALID` | 400 | 金额小于等于 0 | 否 | 修正参数 | 否 |
| `ORDER_NOT_FOUND` | 404 | 订单不存在或无权访问 | 否 | 提示订单不存在 | 否 |

## 5. 兼容性

<本次变更是否兼容旧调用方；不兼容时的迁移方式与旧接口下线时间。只新增字段与错误码视为兼容。>

## 变更记录

| 日期 | 内容 | 变更人 |
| --- | --- | --- |
| <YYYY-MM-DD> | 初稿 | <姓名> |
