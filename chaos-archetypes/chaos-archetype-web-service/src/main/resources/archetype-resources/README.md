# Chaos Web Service

基于 Chaos Framework `chaos-web-service-starter` 生成的 Servlet 业务服务。

## 目录结构

```text
src/main/java/.../
├── Application.java
├── interfaces/rest        HTTP 接口：参数校验、Request/Response 转换（TodoController）
├── application
│   ├── service            用例编排、权限声明、事件发布（TodoApplicationService）
│   ├── port               读侧查询端口，返回 Result（TodoQueryRepository）
│   ├── command            写用例入参（CreateTodoCommand）
│   └── result             应用层读结果（TodoResult）
├── domain                 不依赖 Spring：model/todo（聚合根 Todo 及其枚举、值对象）、
│                          repository（聚合写仓储 TodoRepository）、event（TodoCreatedEvent）
└── infrastructure
    ├── config             本服务的 Spring @Configuration 装配（按需新增）
    └── persistence        InMemoryTodoStore；repository/TodoRepositoryImpl（写）、
                           repository/TodoQueryRepositoryImpl（读）
```

## 本地运行

```bash
mvn verify                 # 离线即可通过的冒烟测试
mvn spring-boot:run        # 启动在 8080，日志中会打印 Chaos 启动报告
```

调用接口需要授权服务器签发的 token（`application.yml` 默认指向 `http://localhost:9000`），
可用 `chaos-archetype-auth-server` 生成一个授权服务器，登录用户需要 `todo:read` / `todo:write` 权限：

```bash
curl -H "Authorization: Bearer <access_token>" http://localhost:8080/api/todos/list
curl -X POST -H "Authorization: Bearer <access_token>" -H "Idempotency-Key: $(uuidgen)" \
     -H "Content-Type: application/json" -d '{"title":"hello"}' http://localhost:8080/api/todos/create
```

## 上线前

1. 追加 `chaos-redis-starter`（生产环境不允许内存限流、幂等和 Noop token 黑名单，否则启动失败）。
2. 按 `application-prod.yml` 注入环境变量，并以 `prod` profile 启动。
3. 如果需要数据库，追加 `chaos-mybatis-starter`，在 `infrastructure/persistence/{po,mapper,converter}` 下实现持久化映射，替换 `InMemoryTodoStore` 与两个仓储实现。
4. 对照 Chaos 文档中的“业务服务生产检查清单”逐项确认。
