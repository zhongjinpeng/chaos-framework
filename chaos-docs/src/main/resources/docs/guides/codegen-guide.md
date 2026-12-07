# 代码生成器（`chaos-codegen`）使用与自定义模板手册

`chaos-codegen` 是完全独立于运行时业务包的企业级代码生成引擎（业务服务无需在运行时引入它），同时支持 **DDD 战术架构** 与 **传统四层 CRUD 架构**，并内置手工业务代码保护区合并、Dry-Run 预览与自定义模板覆盖能力。

---

## 1. 核心特性一览

| 能力维度 | 实现机制 |
| --- | --- |
| **双数据源元数据输入** | `JdbcSchemaInspector`（在线连接 MySQL / PostgreSQL / H2 元数据）+ `SqlDdlSchemaParser`（零数据库离线解析 `CREATE TABLE` 脚本） |
| **双架构风格输出** | `ArchitectureStyle.DDD`（Aggregate / Repository / PO / Converter / Command / Query / Result / ApplicationService / Controller）与 `ArchitectureStyle.LAYERED`（Entity / Mapper / DTO / VO / Service / ServiceImpl / Controller） |
| **按需裁剪产物（`ArtifactKind`）** | 支持 `ALL` 或按需组合 `ENTITY`、`MAPPER`、`DTO`、`VO`、`SERVICE`、`CONTROLLER`、`API`（OpenFeign 客户端契约） |
| **开箱即用注解规范** | 自动生成 Jakarta Validation（`@NotBlank`、`@NotNull`、`@Size`）、SpringDoc OpenAPI（`@Tag`、`@Operation`、`@Schema`）、`@RequireAccess`、`@Idempotent`、写操作的 `@OperationLog`（新增 / 删除，模块名取实体名首字母小写，见[操作日志](../capabilities/audit-log.md)）及中文 JavaDoc（默认 `@author Michael`） |
| **增量重生成防覆盖** | `PreserveRegionMerger` 自动识别并无损保留 `// @chaos-preserve-start:<id>` 与 `// @chaos-preserve-end:<id>` 之间的手工扩展代码 |
| **Dry-Run 与 Diff 预览** | `dryRun=true` 时不触碰磁盘文件，直接输出标准 Unified Diff 变更预览 |

---

## 2. 防覆盖保护区（Preserve Region）工作机制

生成器的聚合根、ApplicationService、ServiceImpl 与 Controller 均预置了命名保护区：

```java
public class TradeOrder extends AggregateRoot<Long> {
    // ... 自动生成的字段、工厂方法与访问器 ...

    // @chaos-preserve-start:domain-methods
    public void applyDiscount(BigDecimal discount) {
        if (discount.signum() < 0) {
            throw new DomainException("折扣金额不能为负数");
        }
        this.totalAmount = this.totalAmount.subtract(discount);
    }
    // @chaos-preserve-end:domain-methods
}
```

当数据库表新增字段（例如增加 `buyer_note VARCHAR(512)`）并再次执行 `chaos generate`（默认 `OverwritePolicy.PRESERVE_REGIONS`）时：
- 字段、构造器、`restore` 与转换器自动同步最新表结构；
- `domain-methods`、`custom-queries`、`custom-endpoints` 保护区内的手工业务代码 **100% 原样保留**。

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
| DDD（`--style ddd`） | `ddd/Aggregate.java.tpl`、`ddd/Repository.java.tpl`、`ddd/PO.java.tpl`、`ddd/Mapper.java.tpl`、`ddd/Converter.java.tpl`、`ddd/RepositoryImpl.java.tpl`、`ddd/CreateCommand.java.tpl`、`ddd/PageQuery.java.tpl`、`ddd/CreateRequest.java.tpl`、`ddd/Result.java.tpl`、`ddd/Response.java.tpl`、`ddd/ApplicationService.java.tpl`、`ddd/Controller.java.tpl` |
| 传统分层（`--style layered`） | `layered/Entity.java.tpl`、`layered/DTO.java.tpl`、`layered/VO.java.tpl`、`layered/Mapper.java.tpl`、`layered/Service.java.tpl`、`layered/ServiceImpl.java.tpl`、`layered/Controller.java.tpl` |
| API 契约（`generate api`） | `api/ApiClient.java.tpl`、`api/DTO.java.tpl` |

模板变量（`{{name}}` 形式）：

| 变量 | 含义 | 示例（表 `t_trade_order`） |
| --- | --- | --- |
| `{{basePackage}}` | 基础包名 | `com.acme.trade` |
| `{{author}}` | `--author`，默认 `Michael` | `Michael` |
| `{{tableName}}` | 表名 | `t_trade_order` |
| `{{tableComment}}` | 表注释 | `交易订单` |
| `{{entityName}}` | 实体名 | `TradeOrder` |
| `{{entityVar}}` | 首字母小写的实体名 | `tradeOrder` |
| `{{restPath}}` | REST 资源路径（不含 `/api/` 前缀） | `trade-orders` |
| `{{serviceName}}` | `--service-name`，默认包名最后一段加 `-service` | `trade-service` |
| `{{pkField}}` | 主键字段名 | `id` |
| `{{pkType}}` | 主键 Java 类型 | `Long` |

自定义模板同样参与手工修改检测：模板渲染结果写入后记入生成清单，后续重新生成按第 2.1 节的规则处理。
