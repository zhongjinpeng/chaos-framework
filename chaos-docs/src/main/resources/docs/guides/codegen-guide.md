# 代码生成器（`chaos-codegen`）使用与自定义模板手册

`chaos-codegen` 是完全独立于运行时业务包的企业级代码生成引擎（业务服务无需在运行时引入它），同时支持 **DDD 战术架构** 与 **传统四层 CRUD 架构**，并内置手工业务代码保护区合并、Dry-Run 预览与自定义模板覆盖能力。

---

## 1. 核心特性一览

| 能力维度 | 实现机制 |
| --- | --- |
| **双数据源元数据输入** | `JdbcSchemaInspector`（在线连接 MySQL / PostgreSQL / H2 元数据）+ `SqlDdlSchemaParser`（零数据库离线解析 `CREATE TABLE` 脚本） |
| **双架构风格完整 CRUD** | `ArchitectureStyle.DDD`（Aggregate / CreatedEvent / 聚合写仓储 Repository / 读端口 Queries / PO / Mapper + `Mapper.xml` / Converter / RepositoryImpl / QueriesImpl / Create&UpdateCommand / PageQuery / Result / ApplicationService / Controller / Request&Response，产物清单见 1.1 节）与 `ArchitectureStyle.LAYERED`（严格对齐 `LayeredArchitectureAssertions`：`entity.*Entity` / `mapper.*Mapper` + `Mapper.xml` / `model.dto.*DTO` / `model.query.*PageQuery` / `model.vo.*VO` / `service.*Service` / `service.impl.*ServiceImpl` / `controller.*Controller`） |
| **按需裁剪产物（`ArtifactKind`）** | 支持 `ALL` 或按需组合 `ENTITY`、`MAPPER`、`DTO`、`VO`、`SERVICE`、`CONTROLLER`、`API`（OpenFeign 客户端契约）与 **`TEST`（离线可运行的 JUnit 5 单元测试）** |
| **语义列注解自动识别** | 自动生成 Jakarta Validation（`@NotBlank`、`@NotNull`、`@Size`）、SpringDoc OpenAPI（`@Tag`、`@Operation`、`@Schema`）、`@RequireAccess`、`@Idempotent`、写操作 `@OperationLog`、PO/Entity 审计自动填充（`@TableField(fill = ...)`）与逻辑删除（`@TableLogic`）；并根据列名/注释语义**自动识别敏感列添加 `@Sensitive` 脱敏、加密列添加 `EncryptedStringTypeHandler` / `@BlindIndex`、字典列绑定 `@Dict`** |
| **增量重生成防覆盖** | `PreserveRegionMerger` 自动识别并无损保留文件头 `custom-imports` 与类体内 `// @chaos-preserve-start:<id>` … `// @chaos-preserve-end:<id>` 之间的手工扩展代码 |
| **Dry-Run 与 Diff 预览** | `dryRun=true` 时不触碰磁盘文件，直接输出标准 Unified Diff 变更预览 |

### 1.1 DDD 风格生成的文件

以表 `t_trade_order`、`--package com.acme.trade` 为例（`src/main/java/com/acme/trade/` 下）：

```text
interfaces/rest/TradeOrderController.java
interfaces/rest/request/{Create,Update}TradeOrderRequest.java
interfaces/rest/response/TradeOrderResponse.java
application/service/TradeOrderApplicationService.java      写走 TradeOrderRepository，详情/分页走 TradeOrderQueries
application/command/{Create,Update}TradeOrderCommand.java
application/query/TradeOrderPageQuery.java
application/result/TradeOrderResult.java
application/port/TradeOrderQueries.java                   读端口：findResultById / page(TradeOrderPageQuery) -> PageResult<TradeOrderResult>
domain/model/tradeorder/TradeOrder.java                    聚合根
domain/repository/TradeOrderRepository.java                extends Repository<TradeOrder, Long>，只有 findById / save / remove，无分页
domain/event/TradeOrderCreatedEvent.java
infrastructure/persistence/po/TradeOrderPO.java
infrastructure/persistence/mapper/TradeOrderMapper.java     （另有 src/main/resources/mapper/TradeOrderMapper.xml）
infrastructure/persistence/converter/TradeOrderConverter.java   PO <-> 聚合、PO -> Result
infrastructure/persistence/repository/TradeOrderRepositoryImpl.java       写仓储实现
infrastructure/persistence/query/TradeOrderQueriesImpl.java   读端口实现，分页按 PageQuery 的筛选字段拼条件
```

`TEST` 产物生成 `src/test/java/com/acme/trade/application/service/TradeOrderApplicationServiceTest.java`。
`ArtifactKind` 与文件的对应：`ENTITY` 生成聚合根、领域事件、写仓储与 PO；`MAPPER` 生成 Mapper、`Mapper.xml`、Converter、写仓储实现与读端口实现；
`SERVICE` 生成应用服务与读端口；`DTO`、`VO`、`CONTROLLER` 分别生成命令/查询/请求、结果/响应与控制器。

---

## 2. 防覆盖保护区（Preserve Region）工作机制

生成器的聚合根、写仓储与读端口及其实现、ApplicationService、ServiceImpl 与 Controller 均预置了文件头 **`custom-imports`** 保护区与类体内方法保护区（避免手工业务方法引入的新类型在二次生成时丢失 `import`）：

```java
package com.acme.trade.domain.model.tradeorder;

import com.chaos.domain.model.AggregateRoot;
import com.chaos.domain.model.DomainException;
// @chaos-preserve-start:custom-imports
import com.acme.trade.domain.model.tradeorder.VipDiscountPolicy;
// @chaos-preserve-end:custom-imports

public class TradeOrder extends AggregateRoot<Long> {
    // ... 自动生成的字段、工厂方法与访问器 ...

    // @chaos-preserve-start:domain-methods
    public void applyDiscount(VipDiscountPolicy policy) {
        BigDecimal discount = policy.calculate(this.totalAmount);
        if (discount.signum() < 0) {
            throw new DomainException("折扣金额不能为负数");
        }
        this.totalAmount = this.totalAmount.subtract(discount);
    }
    // @chaos-preserve-end:domain-methods
}
```

当数据库表新增字段（例如增加 `buyer_mobile VARCHAR(64) COMMENT '买家手机号'`）并再次执行 `chaos generate`（默认 `OverwritePolicy.PRESERVE_REGIONS`）时：
- 字段、构造器、`restore`、转换器、脱敏/加密注解与 `TEST` 单元测试自动同步最新表结构；
- `custom-imports`、`domain-methods`、`custom-queries`、`custom-endpoints` 保护区内的手工 `import` 与业务代码 **100% 原样保留**。

### 2.1 手工修改检测与 `CONFLICT`

保护区合并只能保留标记**内**的代码。为防止标记**外**的手工修改或手写的同名类被静默覆盖，生成器在输出目录维护清单
`.chaos-codegen/checksums.properties`，记录每次写入时文件的“骨架指纹”（剔除保护区内部代码后的 SHA-256）。
该文件建议纳入版本管理。

| 已有文件状态（`--overwrite preserve`，默认） | 结果 |
| --- | --- |
| 骨架指纹与清单一致（未修改，或只改了保护区内部） | 重新生成并保留保护区内代码 |
| 保护区之外有手工修改 | `[CONFLICT]`，不写入 |
| 清单无记录且不含保护区（如手写的同名类） | `[CONFLICT]`，不写入 |
| 清单无记录但含保护区（清单引入前生成的文件） | 重新生成并保留保护区内代码 |

`--overwrite skip` 跳过所有已存在文件；`--overwrite force` 整体覆盖，不做检测。出现 `CONFLICT` 时先用 `--diff` 查看强制覆盖的差异，
把需要保留的代码移入保护区后再用 `force` 重生成。

---

## 3. 自定义命名策略与自定义模板覆盖

### 3.1 表前缀剥离策略（`DefaultNamingStrategy`）
默认剥离常见表前缀 `t_`、`biz_`、`sys_`，例如 `t_trade_order` 映射为 `TradeOrder`。代码中可传入自定义前缀
`new DefaultNamingStrategy(List.of("mall_", "erp_"))`，CLI 使用 `--strip-prefix mall_,erp_`。

### 3.2 自定义模板目录（`--template-dir`）
每一类产物都可以单独覆盖：在模板目录中放入同名 `.tpl` 文件即可，未提供的产物继续使用内置渲染器。

| 风格 | 模板文件（相对 `--template-dir`） |
| --- | --- |
| DDD（`--style ddd`） | `ddd/Aggregate.java.tpl`、`ddd/CreatedEvent.java.tpl`、`ddd/Repository.java.tpl`、`ddd/Queries.java.tpl`、`ddd/PO.java.tpl`、`ddd/Mapper.java.tpl`、`ddd/Mapper.xml.tpl`、`ddd/Converter.java.tpl`、`ddd/RepositoryImpl.java.tpl`、`ddd/QueriesImpl.java.tpl`、`ddd/CreateCommand.java.tpl`、`ddd/UpdateCommand.java.tpl`、`ddd/PageQuery.java.tpl`、`ddd/CreateRequest.java.tpl`、`ddd/UpdateRequest.java.tpl`、`ddd/Result.java.tpl`、`ddd/Response.java.tpl`、`ddd/ApplicationService.java.tpl`、`ddd/Controller.java.tpl`、`ddd/ApplicationServiceTest.java.tpl` |
| 传统分层（`--style layered`） | `layered/Entity.java.tpl`、`layered/DTO.java.tpl`、`layered/UpdateDTO.java.tpl`、`layered/PageQuery.java.tpl`、`layered/VO.java.tpl`、`layered/Mapper.java.tpl`、`layered/Mapper.xml.tpl`、`layered/Service.java.tpl`、`layered/ServiceImpl.java.tpl`、`layered/Controller.java.tpl`、`layered/ServiceImplTest.java.tpl` |
| API 契约（`generate api`） | `api/ApiClient.java.tpl`、`api/DTO.java.tpl` |

模板变量（`{{name}}` 形式）：

| 变量 | 含义 | 示例（表 `t_trade_order`） |
| --- | --- | --- |
| `{{basePackage}}` | 基础包名 | `com.acme.trade` |
| `{{author}}` | `--author`，默认取系统属性 `user.name`（为空时为 `chaos`）；已按 Javadoc 上下文转义 | `zhangsan` |
| `{{tableName}}` | 表名 | `t_trade_order` |
| `{{tableComment}}` | 表注释 | `交易订单` |
| `{{entityName}}` | 实体名 | `TradeOrder` |
| `{{domainPackage}}` | 聚合根所在的包（`domain.model` 下一个聚合一个子包） | `com.acme.trade.domain.model.tradeorder` |
| `{{repositoryPackage}}` | 聚合写仓储接口所在的包 | `com.acme.trade.domain.repository` |
| `{{eventPackage}}` | 领域事件所在的包 | `com.acme.trade.domain.event` |
| `{{applicationServicePackage}}` | 应用服务所在的包 | `com.acme.trade.application.service` |
| `{{portPackage}}` | 应用层端口（读侧 `*Queries`）所在的包 | `com.acme.trade.application.port` |
| `{{entityVar}}` | 首字母小写的实体名 | `tradeOrder` |
| `{{restPath}}` | REST 资源路径（不含 `/api/` 前缀） | `trade-orders` |
| `{{serviceName}}` | `--service-name`，默认包名最后一段加 `-service` | `trade-service` |
| `{{pkField}}` | 主键字段名 | `id` |
| `{{pkType}}` | 主键 Java 类型 | `Long` |

**列循环与条件区块**

`{{#columns}} … {{/columns}}` 遍历全部列，`{{#editableColumns}} … {{/editableColumns}}` 只遍历业务可编辑列（不含主键和框架维护的审计、租户、版本列）。区块内除表级变量外还可使用：

| 变量 | 含义 |
| --- | --- |
| `{{columnName}}` | 列名，已按 Java 字符串字面量转义 |
| `{{fieldName}}` / `{{fieldNameCapitalized}}` | 字段名 / 首字母大写的字段名 |
| `{{javaType}}` / `{{javaImport}}` | Java 类型简名 / 需要 import 的全限定名（无需导入时为空） |
| `{{maxLength}}` | 字符最大长度，未知为 0 |
| `{{columnComment}}` | 列注释，已按 Javadoc 转义，只用于注释 |
| `{{columnCommentLiteral}}` | 列注释，已按字符串字面量转义，只用于双引号内 |
| `{{index}}` | 从 0 开始的序号 |

开关 `first`、`last`、`primaryKey`、`nullable` 用 `{{#开关}}…{{/开关}}`（为真时输出）和 `{{^开关}}…{{/开关}}`（为假时输出）控制，例如分隔符：

```
private static final String COLUMNS = "{{#columns}}{{columnName}}{{^last}}, {{/last}}{{/columns}}";
{{#editableColumns}}
    /** {{columnComment}} */
    private {{javaType}} {{fieldName}};
{{/editableColumns}}
```

模板只解析一次，表注释和列注释里即使出现 `{{…}}` 也只是普通文本。区块未闭合、交叉嵌套或引用了不存在的名称时，生成会失败并指出模板文件。

自定义模板同样参与手工修改检测：模板渲染结果写入后记入生成清单，后续重新生成按第 2.1 节的规则处理。
