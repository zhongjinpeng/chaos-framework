# Chaos Examples（五大参考示例服务）

本目录提供可独立启动、也可经网关全链路联调的 **5 个参考示例服务**（仅作样板验证与联调演示，不对外发布至 Maven 仓库）：

| 模块目录 | 端口 | 架构风格与展示重点 |
| --- | --- | --- |
| `example-gateway/` | `8080` | Spring Cloud Gateway 边缘网关（JWT 验签、黑名单、租户校验、粗粒度 RBAC/ABAC、限流、灰度打标、熔断舱壁） |
| `example-auth-server/` | `9000` | OAuth2 统一授权中心（多租户 `password` / `sms_code` 登录、登录锁定、Refresh Token 防重放与会话互踢） |
| `example-order/` | `8081` | 多模块 DDD 微服务（`order-api` OpenFeign 对外契约 + `order-server` 聚合根、幂等、ABAC、多租户与二级缓存） |
| `example-mall/` | `8082` | DDD 模块化服务（`inventory` / `promotion` / `checkout` 业务包门面与领域事件协作、`SagaCoordinator` 结算编排、跨服务调用 `order-api`） |
| `example-crm/` | `8083` | 多模块传统四层 CRUD 服务（`crm-api` + `crm-server`：客户管理、积分审批流程引擎、字段加密与盲索引、字典翻译、业务单号、数据变更追踪） |

## 快速启动与验证

```bash
# 1. 启动本地联调基础设施（Redis 7.4、MySQL 8.4、Nacos 2.4.3、Kafka 3.9.0，可选）
docker compose -f chaos-examples/docker-compose.yml up -d

# 2. 编译全部示例工程（在仓库根目录执行）
./mvnw -B -pl chaos-examples/example-auth-server,chaos-examples/example-gateway,chaos-examples/example-order/order-server,chaos-examples/example-mall/mall-server,chaos-examples/example-crm/crm-server -am test

# 3. 一键运行核心 JWT 链路冒烟（需本机 localhost:6379 有可用 Redis）
scripts/smoke-examples-jwt.sh
```

> 生产环境（`prod` profile）下各服务通过 `management.server.port: 9090` 暴露内部探针与 `/actuator/prometheus`，主业务端口仅开放 `/actuator/health/**`。

## 详细文档

完整的启动顺序、测试账号、网关路由与 `curl` 调用步骤统一维护在框架文档中心，避免重复维护漂移：

- [chaos-examples 模块手册](../chaos-docs/src/main/resources/docs/modules/chaos-examples.md)
- [5 分钟上手](../chaos-docs/src/main/resources/docs/getting-started.md)
- [跨服务调用与同服务模块协作](../chaos-docs/src/main/resources/docs/guides/service-and-module-communication.md)
