# chaos-examples

## 职责

提供结构清晰的五大顶层示例服务（每个微服务最多包含 `*-api` 与 `*-server` 两个 Maven 模块；同一服务内多业务模块按顶层业务包隔离并由架构单测守卫，完整覆盖 **DDD** 与 **LAYERED 传统四层** 双架构范式）：

```text
chaos-examples/
├── example-gateway/          Spring Cloud Gateway 统一入口（鉴权、租户校验、限流、黑名单、Trace 透传）
├── example-auth-server/      OAuth2 授权服务器（password / sms_code 登录、JWT 与 Redis/Opaque Token、同端互踢）
├── example-order/            订单微服务（DDD 标准【order-api + order-server】结构）
│   ├── order-api             对外二方契约（OrderApiClient OpenFeign 接口、OrderDTO、CreateOrderApiRequest、OrderErrorCode）
│   └── order-server          DDD 四层业务实现与启动模块（Web、Security、MyBatis-Plus、多租户、数据权限、Outbox）
├── example-mall/             商城微服务（DDD【单 mall-server 内多业务包 + 跨服务调 order-api】样板）
│   └── mall-server           内含 inventory / promotion / checkout 三个业务包（Facade 门面 + 领域事件 + Saga 补偿）
└── example-crm/              CRM 微服务（LAYERED 传统四层【crm-api + crm-server 多业务包 + 跨服务调 order-api】样板）
    ├── crm-api               对外二方契约（CustomerApiClient OpenFeign 接口、CustomerProfileDTO、CrmErrorCode）
    └── crm-server            内含 customer / points / ticket 三个业务包（Service 共享本地事务 + REQUIRES_NEW 事件监听 + 事务外远程核验；points 含大额积分发放审批流程：条件分流、总监会签、流程结束回写积分）
```

跨服务与同服务跨模块协作的完整设计规范见 [跨服务远程调用与同服务跨模块协作开发指南](../guides/service-and-module-communication.md)。

示例工程只依赖 starter，不直接依赖 autoconfigure。可通过根目录 [docker-compose.yml](../../../../../../chaos-examples/docker-compose.yml) 一键拉起 Redis 7.4、MySQL 8.4、Nacos 2.4.3 与 Kafka 3.9.2；`example-order-service` 内含 `ExampleOrderArchitectureTest`、`OrderApiContractTest` 与 `OrderComponentsAndControllerTest`。

## 启动顺序

前置条件：

- 本机 `localhost:6379` 有可用 Redis。`example-order-service` 引入 `chaos-redis-starter`，Redisson 启动即连接，JWT 链路也需要。
- 不需要 Nacos：`example-order-service` 默认关闭 Nacos discovery/config；需要时激活 `nacos` profile，并用 `NACOS_SERVER_ADDR` 指定地址。
- 示例配置中的 `{noop}chaos-secret`、演示账号等仅限本地使用；以 `prod`/`production`/`prd` profile 启动时生产安全检查会直接阻止启动。

JWT 全链路启动（五大服务）：

```bash
# 1. 授权中心（9000）
./mvnw -pl chaos-examples/example-auth-server -am spring-boot:run

# 2. DDD 订单服务（8081）、DDD 商城服务（8082，跨服务调 order-api）、传统分层 CRM 服务（8083）
./mvnw -pl chaos-examples/example-order/order-server -am spring-boot:run -Dspring-boot.run.profiles=jwt-token
./mvnw -pl chaos-examples/example-mall/mall-server -am spring-boot:run
./mvnw -pl chaos-examples/example-crm/crm-server -am spring-boot:run

# 3. API 网关（8080，路由 /api/orders/** -> 8081、/api/mall/** -> 8082、/api/crm/** -> 8083）
./mvnw -pl chaos-examples/example-gateway -am spring-boot:run
```

需要 H2 控制台时，为 order-server 追加 `dev` profile（如 `jwt-token,dev`）。

Redis/reference token 链路（order-server 的 introspection 密钥从环境变量读取）：

```bash
export CHAOS_EXAMPLE_OPAQUE_CLIENT_SECRET=chaos-secret
./mvnw -pl chaos-examples/example-auth-server -am spring-boot:run -Dspring-boot.run.profiles=redis-token
./mvnw -pl chaos-examples/example-order/order-server -am spring-boot:run -Dspring-boot.run.profiles=redis-token
./mvnw -pl chaos-examples/example-gateway -am spring-boot:run -Dspring-boot.run.profiles=redis-token
```

自动化冒烟见 [测试与 CI](../testing-and-ci.md#6-示例链路冒烟)。

## JWT 登录示例

用户名密码登录：

```bash
curl -u chaos-client:chaos-secret \
  -H 'X-Device-Id: web-001' \
  -d 'grant_type=password&username=admin&password=123456&scope=read write' \
  http://localhost:9000/oauth2/token
```

手机号验证码登录：

```bash
curl -u chaos-client:chaos-secret \
  -d 'grant_type=sms_code&mobile=13800000000&code=123456&device_id=ios-001&scope=read' \
  http://localhost:9000/oauth2/token
```

访问订单服务：

```bash
curl -H "Authorization: Bearer ${access_token}" \
  -H 'X-Tenant-Id: tenant-a' \
  http://localhost:8080/api/orders/page
```

创建订单（`example-order`）：

```bash
curl -X POST http://localhost:8080/api/orders/create \
  -H "Authorization: Bearer ${access_token}" \
  -H 'X-Tenant-Id: tenant-a' \
  -H 'Idempotency-Key: order-demo-001' \
  -H 'Content-Type: application/json' \
  -d '{"orderNo":"A-20260524-1001","buyerId":"10001","amount":199.90}'
```

商城 Saga 结算下单（`example-mall`：预占库存 → 核销优惠券 → 远程调 `order-api` 创建订单，任一步失败自动触发反向补偿）：

```bash
curl -X POST http://localhost:8080/api/mall/checkouts/submit \
  -H "Authorization: Bearer ${access_token}" \
  -H 'X-Tenant-Id: tenant-a' \
  -H 'Idempotency-Key: checkout-demo-001' \
  -H 'Content-Type: application/json' \
  -d '{"orderNo":"M-20260524-2001","skuCode":"SKU-PRO-01","quantity":2,"unitPrice":99.50,"couponCode":"CPN-10"}'
```

CRM 客户档案（分层 CRUD、手机号字段 AES-GCM 加密与 `@BlindIndex` 盲索引、`@Dict` 字典标签翻译、业务单号生成与 `@TrackChanges` 数据变更记录）与大额积分审批流程（`example-crm`）：

```bash
# 1. 创建客户档案（自动生成客户单号、加密敏感列并返回字典 Label）
curl -X POST http://localhost:8080/api/crm/customers/create \
  -H "Authorization: Bearer ${access_token}" \
  -H 'X-Tenant-Id: tenant-a' \
  -H 'Idempotency-Key: customer-demo-001' \
  -H 'Content-Type: application/json' \
  -d '{"customerCode":"CUST-001","customerName":"张伟","mobile":"13800001234","level":"VIP"}'

# 2. 提交大额积分发放审批单（触发排他网关条件分流与会签节点，审批完结事务内自动回写积分）
curl -X POST http://localhost:8083/api/points-approvals/submit \
  -H "Authorization: Bearer ${access_token}" \
  -H 'X-Tenant-Id: tenant-a' \
  -H 'Idempotency-Key: points-approval-001' \
  -H 'Content-Type: application/json' \
  -d '{"customerId":1,"points":5000,"reason":"年度核心客户回馈"}'
```

## Redis Token 和互踢

启用 `redis-token` profile 后，授权服务器签发 reference token，Gateway 和资源服务通过 `/oauth2/introspect` 校验 token。

示例配置：

```yaml
chaos:
  authorization:
    token:
      type: redis
    kickout:
      enabled: true
      scope: global
      session-registry-type: redis
```

同一个用户再次登录后，旧授权会被移除；reference token 经 introspection 会立即失效。

## Actuator 与 Prometheus 监控暴露

- **本地开发（默认 profile）**：为便于本机直连验证，各示例服务在自身端口开放 `health,info,prometheus,metrics`（业务端口仍受资源服务器鉴权保护，授权中心与网关白名单仅默认开放 `/actuator/health/**`）。
- **生产部署（`prod` profile 与 `deploy/k8s/*.yaml`）**：五大示例服务统一启用独立内部管理端口 `management.server.port: 9090`（不经外部 Ingress 暴露），K8s 三态探针与 Prometheus `ServiceMonitor` 均采集容器内部 `:9090/actuator/prometheus`，主业务端口不开放 `/actuator/prometheus`。

## Smoke 脚本

JWT 示例链路可以通过脚本自动验证：

```bash
scripts/smoke-examples-jwt.sh
```

脚本会启动 auth-server、order-service 和 gateway，完成 password grant 登录、Gateway 查询订单、Gateway 创建订单和 Prometheus 指标检查。日志写入：

```text
target/smoke-logs
```

## 示例账号

```text
admin     / 123456 / 13800000000 / tenant-a / order:read,order:create,order:cancel
operator  / 123456 / 13900000000 / tenant-b / order:read
```

## 注意事项

- 默认 JWT 链路关闭互踢，避免没有共享黑名单时产生“授权服务器已互踢、资源服务仍接受旧 JWT”的误解。
- Redis/reference token 链路使用 opaque introspection，适合演示立即撤销和全局互踢。
- 订单服务使用 H2 内存库和 MyBatis Plus 租户拦截器；真实业务应替换为 MySQL、PostgreSQL 或企业数据库。
- 生产环境必须配置固定 RSA PEM 密钥或开启 `chaos.authorization.jwt.store-type=redis` 共享密钥集，示例里的临时 JWK 只适合本地开发。
- Gateway 默认白名单只包含 `/actuator/health/**`（订单公开 ping 接口按需显式声明），Prometheus 指标在生产环境统一经内部管理端口 `9090` 暴露。
