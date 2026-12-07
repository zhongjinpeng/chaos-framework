# chaos-docs

## 职责

以 Markdown 维护框架的业务项目规范、开发指南、配置与部署、模块手册和框架维护文档，位于 `chaos-docs/src/main/resources/docs/`。

## 使用方式

直接从仓库根目录 [README.md](../../../../../../README.md) 或文档总导航 [index.md](../index.md) 进入阅读。

本模块 `packaging` 为 `pom` 且声明 `maven.deploy.skip=true`，**不打包、不发布至中央仓库**，亦不进入公共 BOM `chaos-dependencies`，对业务运行时零侵入。

## 标准目录分层结构

```text
chaos-docs/src/main/resources/docs/
├── index.md                     文档导航（场景选型表与全部文档索引）
├── getting-started.md           5 分钟上手
├── architecture.md              模块树、依赖方向规则、模块职责与粒度决策
├── configuration-index.md       配置前缀速查与生产风险提示
├── configuration-reference.md   全量配置参考（scripts/generate-configuration-reference.py 生成，禁止手改）
├── deployment.md                Docker 与 Kubernetes 部署
├── diagnostics.md               启动报告、Actuator Health、诊断错误目录与常见问题
├── exception-reliability.md     异常分层、错误码与 HTTP 状态约定
├── testing-and-ci.md            测试分层、CI、集成测试、生成工程验证与示例冒烟
├── release-governance.md        版本、BOM、API 兼容检查与发布清单
├── optimization-roadmap.md      未闭环事项与已知设计边界
│
├── standards/                   业务项目开发规范、设计文档规范与设计文档模板（CLI 打包使用 templates/）
├── guides/                      开发指南（DDD、分层、多租户、跨服务协作、CLI、代码生成）
├── capabilities/                跨模块横切能力（访问控制、锁、幂等、缓存、日志、国际化、指标、流程引擎）
├── modules/                     与 Maven 模块一一对应的参考手册
├── checklists/                  生产检查清单（web-service / gateway / auth-server）
├── templates/                   开发 / 生产配置模板（与 archetype 一致，受架构测试校验）
├── decisions/                   已落地的技术决策记录
└── proposals/                   尚未落地的设计提案
```

## 维护治理规则

1. **真实模块一一对应**：`modules/` 下只放仓库真实存在的模块手册；规划中尚未落地的方案放入 `proposals/`，已落地的技术选型记录放入 `decisions/`；会话过程中的审计与交付报告不入库，结论写入 `CHANGELOG.md` 与 `optimization-roadmap.md`。
2. **自动生成文档禁手改**：修改 `@ConfigurationProperties` 或其字段 JavaDoc 后，必须先编译再执行 `python3 scripts/generate-configuration-reference.py` 重新生成 `configuration-reference.md`。
3. **配置模板双向同步**：修改 `templates/<scenario>/application*.yml` 后必须同步 `chaos-archetypes`，由 `ArchetypeArchitectureTest` 与 `ConfigurationTemplatesTest` 自动校验。
4. **零断链约束**：新增、移动或重命名文档时，同步更新 `index.md` 与根 `README.md`，确保所有仓库内相对路径链接可解析。
