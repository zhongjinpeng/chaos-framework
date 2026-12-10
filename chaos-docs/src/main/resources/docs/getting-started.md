# 5 分钟上手

目标：从零得到一个能跑、能测、能看到 Chaos 启动报告的业务服务，并知道下一步该加什么。

前置：JDK 21、Maven 3.9+。以下以 chaos `3.0.0` 为例。

## 方式一：使用 Chaos CLI 生成（推荐，支持 11 套工程模板）

在框架仓库内（或全局安装 CLI 后）通过 `scripts/chaos create project` 一键生成标准化工程骨架、分层/DDD 目录、架构测试与设计文档模板：

```bash
# 生成 DDD 微服务工程（默认生产配置采用 JWT + Redis 黑名单撤销）
./scripts/chaos create project todo-service --template ddd --group-id com.acme --package com.acme.todo
cd todo-service
```

常用 `--template` 选项：`ddd`、`layered`、`reactive-service`（WebFlux 响应式服务）、`microservice`（`-api` + `-service` 多模块）、`gateway`、`auth-server`、`job-worker`、`mq-consumer`、`monolith`、`multi-tenant`、`api-service`。详见 [CLI 手册](guides/cli-guide.md)。

## 方式二：使用 Maven Archetype 生成（脱离仓库离线可用）

```bash
mvn archetype:generate -B \
  -DarchetypeGroupId=com.chaos \
  -DarchetypeArtifactId=chaos-archetype-web-service \
  -DarchetypeVersion=3.0.0 \
  -DgroupId=com.acme -DartifactId=todo-service -Dpackage=com.acme.todo
cd todo-service
```

| 我要搭建 | archetype |
| --- | --- |
| Servlet 业务服务 | `chaos-archetype-web-service` |
| API 网关 | `chaos-archetype-gateway` |
| OAuth2 授权服务器 | `chaos-archetype-auth-server` |

生成的项目已经包含：

- `chaos-boot-parent` 作为 parent（依赖版本、Java 21、打包约定都不用再配）；
- 对应的场景 starter；
- 开发 / 生产两份配置（Archetype 内容与 [配置模板](templates/README.md) 一致；CLI 模板默认生产配置采用 JWT + Redis 黑名单）；
- DDD 分层示例（web-service）与一个离线即可通过的冒烟测试；
- README（本地运行、上线前要做什么）。

## 方式三：已有项目手工接入

```xml
<parent>
    <groupId>com.chaos</groupId>
    <artifactId>chaos-boot-parent</artifactId>
    <version>3.0.0</version>
    <relativePath/>
</parent>

<dependencies>
    <dependency>
        <groupId>com.chaos</groupId>
        <artifactId>chaos-web-service-starter</artifactId>
    </dependency>
</dependencies>
```

已有公司级 parent 时，改为在 `dependencyManagement` 中 import `com.chaos:chaos-dependencies:3.0.0`（type pom、scope import），
并参考 [chaos-boot-parent](modules/chaos-boot-parent.md) 补齐 `-parameters` 与打包插件。
配置从 [templates/web-service/application.yml](templates/web-service/application.yml) 复制。

## 第一步：跑测试

```bash
mvn verify
```

不需要授权服务器、数据库或 Redis。web-service 的测试用 `chaos-test-support` 直接模拟登录用户，
覆盖“未登录 401 / 有权限创建与查询 / 无权限 403”三种情况。

## 第二步：启动，看启动报告

```bash
mvn spring-boot:run
```

日志中会出现类似内容（只保留运行地址和需要处理的问题）：

```text
Chaos 启动报告 | 应用 todo-service | profile [default] | 生产模式 否 | fail-fast 开
  运行环境  类型=SERVLET | 绑定地址=0.0.0.0 | 应用端口=8080 | 管理端口=8080
  访问地址（3）
    application      http://localhost:8080/ [已启用]
    actuator         http://localhost:8080/actuator [已暴露]
    health           http://localhost:8080/actuator/health [已暴露]
  诊断（1）
    [INFO] production-safety：当前使用开发用实现 InMemoryRateLimiter、InMemoryIdempotentRepository、NoopJwtRevocationService，以生产 profile 启动时会被生产安全检查阻断
           怎么修：上线前引入 chaos-redis-starter 并配置 spring.data.redis.*，Redis 实现会自动替换这些兜底实现
```

完整功能状态、配置明细及报告字段说明见 [`/actuator/health`](diagnostics.md)。

## 第三步：调用接口

业务接口需要授权服务器签发的 token。最快的方式是再生成一个授权服务器：

```bash
mvn archetype:generate -B -DarchetypeGroupId=com.chaos -DarchetypeArtifactId=chaos-archetype-auth-server \
  -DarchetypeVersion=3.0.0 -DgroupId=com.acme -DartifactId=auth-server -Dpackage=com.acme.auth
cd auth-server && mvn spring-boot:run          # 需要本机 Redis（localhost:6379）

curl -u chaos-client:chaos-secret \
     -d 'grant_type=password&username=admin&password=admin123&scope=read write' \
     http://localhost:9000/oauth2/token
```

用返回的 `access_token` 调用业务服务：

```bash
curl -X POST http://localhost:8080/api/todos/create \
     -H "Authorization: Bearer <access_token>" -H "Idempotency-Key: first" \
     -H "Content-Type: application/json" -d '{"title":"hello chaos"}'
curl http://localhost:8080/api/todos/list -H "Authorization: Bearer <access_token>"
```

响应被统一包装为 `{"code":"0","message":"success","data":...,"traceId":"..."}`。

## 下一步

| 还需要 | 做什么 |
| --- | --- |
| 数据库 / 多租户 SQL 隔离 | 追加 `chaos-mybatis-starter`，配置见 [addons/mybatis.yml](templates/addons/mybatis.yml) |
| 上线（多实例） | 追加 `chaos-redis-starter`，按 [业务服务生产检查清单](checklists/web-service.md) 逐项确认 |
| 可靠消息 | 追加 `chaos-mq-starter`，先执行 outbox 建表脚本，见 [chaos-mq](modules/chaos-mq.md#jdbc-outbox-持久化适配) |
| 统一入口 | 用 `chaos-archetype-gateway` 生成网关，见 [网关生产检查清单](checklists/gateway.md) |
| 所有配置项 | [配置参考（自动生成）](configuration-reference.md) |
| 该选哪些 starter | [Starter 选型](modules/chaos-starters.md) |
