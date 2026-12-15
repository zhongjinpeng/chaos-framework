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
    └── crm-server            内含 customer / points / ticket 三个业务包与 assistant 坐席助手（Service 共享本地事务 + REQUIRES_NEW 事件监听 + 事务外远程核验；points 含大额积分发放审批流程：条件分流、总监会签、流程结束回写积分）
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

商城 Saga 结算下单（`example-mall`：询价优惠券 → Saga 预占库存 → 远程调 `order-api` 创建订单，远程建单失败时自动释放已预占库存）。
结算 Saga 是注册为 Bean 的 `SagaDefinition`，由框架装配的 `SagaCoordinator` 执行；`chaos.process.saga.store=jdbc`（`prod` profile）时进度持久化，进程崩溃后由恢复任务补偿。
演示库存按租户隔离，每个租户的 `SKU-BOOK-JAVA` 初始 100 件、`SKU-CLOUD-PRO` 50 件（内存存储，重启后重置）：

```bash
curl -X POST http://localhost:8080/api/mall/checkouts/submit \
  -H "Authorization: Bearer ${access_token}" \
  -H 'X-Tenant-Id: tenant-a' \
  -H 'Idempotency-Key: checkout-demo-001' \
  -H 'Content-Type: application/json' \
  -d '{"orderNo":"M-20260524-2001","skuCode":"SKU-BOOK-JAVA","quantity":2,"unitPrice":99.50,"couponCode":"VIP10"}'
```

CRM 客户档案（分层 CRUD、手机号响应脱敏 `@Sensitive`、`@Dict` 字典标签翻译、`@TrackChanges` 数据变更记录）与大额积分审批流程（`example-crm`，业务单号生成、条件分流、总监会签）。
接口都在 `/api/crm/**` 下，经网关访问；积分流水的租户取自登录态，请求体不接受租户字段：

```bash
# 1. 创建客户档案（返回脱敏手机号与字典 Label）
curl -X POST http://localhost:8080/api/crm/customers/create \
  -H "Authorization: Bearer ${access_token}" \
  -H 'X-Tenant-Id: tenant-a' \
  -H 'Idempotency-Key: customer-demo-001' \
  -H 'Content-Type: application/json' \
  -d '{"customerCode":"CUST-001","name":"张伟","mobile":"13800001234","level":"VIP"}'

# 2. admin 提交积分发放审批单（不超过 5000 走经理审批，超过 5000 走总监会签；会签总监由服务端
#    example.points-approval.directors 确定，申请人不能审批自己的申请）
curl -X POST http://localhost:8080/api/crm/points-approvals/submit \
  -H "Authorization: Bearer ${access_token}" \
  -H 'X-Tenant-Id: tenant-a' \
  -H 'Idempotency-Key: points-approval-001' \
  -H 'Content-Type: application/json' \
  -d '{"customerId":1,"points":5000,"reason":"年度核心客户回馈","refBizNo":"CARE-2026-001"}'

# 3. 用演示经理账号 manager / 123456（crm-manager 角色）登录得到 ${manager_token}，查询待办、领取并同意。
#    领取与办理都要带上待办里的 requestId；超过 5000 的申请改用演示总监账号 director / 123456 直接办理。
curl -H "Authorization: Bearer ${manager_token}" -H 'X-Tenant-Id: tenant-a' \
  'http://localhost:8080/api/crm/points-approvals/todo?pageNo=1&pageSize=10'
curl -X POST http://localhost:8080/api/crm/points-approvals/claim \
  -H "Authorization: Bearer ${manager_token}" -H 'X-Tenant-Id: tenant-a' -H 'Content-Type: application/json' \
  -d '{"taskId":"<taskId>","requestId":<requestId>,"version":<version>}'
curl -X POST http://localhost:8080/api/crm/points-approvals/complete \
  -H "Authorization: Bearer ${manager_token}" -H 'X-Tenant-Id: tenant-a' -H 'Content-Type: application/json' \
  -d '{"taskId":"<taskId>","requestId":<requestId>,"version":<领取后的 version>,"action":"approve","comment":"同意"}'
```

## CRM 坐席助手（chaos-ai）

`example-crm` 的 `assistant` 包演示对话助手：坐席用自然语言查询客户档案、积分余额，并在确认后创建售后工单。
默认连接本机 Ollama，模型、地址都可通过环境变量切换（`AI_BASE_URL`、`AI_MODEL`、`AI_API_KEY`）。

```bash
# 启动 Ollama 并拉取 qwen2.5:3b（约 2 GB，只需一次；可用 AI_MODEL 指定其它支持工具调用的模型）
docker compose -f chaos-examples/docker-compose.yml --profile ai up -d

# 改用通义千问等云端模型时不需要 Ollama：
# AI_BASE_URL=https://dashscope.aliyuncs.com/compatible-mode/v1 AI_API_KEY=sk-... AI_MODEL=qwen-plus

# admin 登录后提问，回复以 SSE 流式返回（事件 text / tool / done / error）
curl -N -X POST http://localhost:8080/api/crm/assistant/conversations/demo1/messages \
  -H "Authorization: Bearer ${access_token}" -H 'X-Tenant-Id: tenant-a' -H 'Content-Type: application/json' \
  -d '{"message":"客户 1 是什么等级？现在有多少积分？"}'

# 要求建单时助手不会直接执行，done 事件里返回 pendingToolCalls，确认后才创建
curl -N -X POST http://localhost:8080/api/crm/assistant/conversations/demo1/messages \
  -H "Authorization: Bearer ${access_token}" -H 'X-Tenant-Id: tenant-a' -H 'Content-Type: application/json' \
  -d '{"message":"客户 1 的订单 <orderNo> 收到的商品破损，帮我建个售后工单"}'
curl -N -X POST http://localhost:8080/api/crm/assistant/conversations/demo1/confirmations \
  -H "Authorization: Bearer ${access_token}" -H 'X-Tenant-Id: tenant-a' -H 'Content-Type: application/json' \
  -d '{"approvedToolCallIds":["<pendingToolCalls[0].id>"]}'

# 历史、待确认操作与删除会话
curl -H "Authorization: Bearer ${access_token}" -H 'X-Tenant-Id: tenant-a' \
  http://localhost:8080/api/crm/assistant/conversations/demo1/messages
```

要点：

- 工具在 `assistant.tool.CrmAssistantTools`，每个方法都带与 REST 接口相同的 `@RequireAccess`：用 manager 账号问客户档案时，
  工具返回权限不足，助手如实告知，不会绕过权限。
- 交给模型的客户信息是专门的 `CustomerBriefVO`，不含手机号；`CustomerVO` 上的 `@Sensitive` 只对 HTTP 响应与日志生效。
- 建单工具 `confirm = true`，工单号由业务单号规则 `after-sale-ticket` 生成。
- 会话历史在 Redis（已引入 chaos-redis-starter）；`prod` profile 开启每人每日 token 配额与调用审计。
- 小模型的工具调用不够稳定，演示效果不理想时换 `qwen2.5:7b` 或云端模型。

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
admin     / 123456 / 13800000000 / tenant-a / 角色 admin；订单、结算、CRM 客户与积分（含提交审批）
operator  / 123456 / 13900000000 / tenant-b / order:read
manager   / 123456 / 13600000001 / tenant-a / 角色 crm-manager；crm:points:read,crm:points:approve（领取普通积分审批）
director  / 123456 / 13600000002 / tenant-a / 角色 crm-director，用户 ID 10004；crm:points:read,crm:points:approve（大额积分会签）
```

## 注意事项

- 默认 JWT 链路关闭互踢，避免没有共享黑名单时产生“授权服务器已互踢、资源服务仍接受旧 JWT”的误解。
- Redis/reference token 链路使用 opaque introspection，适合演示立即撤销和全局互踢。
- 订单服务使用 H2 内存库和 MyBatis Plus 租户拦截器；真实业务应替换为 MySQL、PostgreSQL 或企业数据库。
- 生产环境必须配置固定 RSA PEM 密钥或开启 `chaos.authorization.jwk.store-type=redis` 共享密钥集，示例里的临时 JWK 只适合本地开发。
  使用 Redis 密钥集时必须同时配置 `chaos.authorization.jwk.redis-encryption-key`（`example-auth-server` 生产配置从 Secret 的 `CHAOS_AUTHORIZATION_JWK_REDIS_ENCRYPTION_KEY` 读取），否则签名私钥以明文存放在 Redis。
- 示例服务的租户目录来自 `example.tenants.active` / `example.tenants.frozen`（k8s 中为 ConfigMap 的 `EXAMPLE_TENANTS_ACTIVE` / `EXAMPLE_TENANTS_FROZEN`）。
- 订单服务的 `LoggingMessagePublisher` 只打印日志，`prod` profile 下不注册：生产环境没有 Kafka/RocketMQ 发布器时 Outbox 消息保留在表中，不会被标记为已发送。
- Gateway 默认白名单只包含 `/actuator/health/**`（订单公开 ping 接口按需显式声明），Prometheus 指标在生产环境统一经内部管理端口 `9090` 暴露。
