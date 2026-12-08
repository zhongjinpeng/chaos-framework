# 字典与枚举翻译

接口返回状态、类型等编码时，自动追加对应的文案字段，前端不必维护一份“编码 → 文案”的映射；需要下拉选项时调用字典接口获取。

## 组成

| 类型 | 模块 | 说明 |
| --- | --- | --- |
| `@Dict` | chaos-core（`com.chaos.core.dict`） | 标注响应字段取值是某个字典的编码 |
| `DictionaryProvider` | chaos-core | 字典来源 SPI |
| `DictEnum` / `EnumDictionaryProvider` | chaos-core | 枚举字典，在配置中登记 |
| `ContextAwareCompositeDictionaryProvider` | chaos-autoconfigure | 按 `@Order` 聚合多个字典源，供 JSON 序列化、字典接口与 Excel 导入导出共用 |
| `DictJacksonModule` | chaos-web | 响应 JSON 中为 `@Dict` 字段追加 `<字段名>Label` |
| `DictionaryController` | chaos-web | `GET /api/dicts/items?type=`，默认关闭 |
| `@ExcelColumn(dictType = "...")` | chaos-excel | Excel 导出编码转文案、导入文案反查编码、导入模板自动填充下拉框 |

## 使用

枚举实现 `DictEnum`，`code()` 是存库与传输的值（不要用 `name()` / `ordinal()`，改名或调整顺序会让存量数据失效）：

```java
public enum OrderStatus implements DictEnum {
    CREATED("CREATED", "已创建"),
    PAID("PAID", "已支付");
    // 构造器与 code()、label() 实现省略
}
```

```yaml
chaos:
  web:
    dict:
      enums:
        order_status: com.acme.order.domain.OrderStatus
      endpoint-enabled: true     # 开放 GET /api/dicts/items?type=，需要登录
```

VO / Response 的字段标注 `@Dict`：

```java
public record OrderResponse(String orderNo, @Dict("order_status") String status) {
}
```

响应：`{"orderNo":"A1","status":"PAID","statusLabel":"已支付"}`。编码不存在或字段为 `null` 时 Label 为 `null`。

## 数据库字典

字典存在数据库表里时，实现 `DictionaryProvider` 并注册为 Bean。序列化每个 `@Dict` 字段都会调用 `label`，实现必须缓存：

```java
@Component
public class SysDictProvider implements DictionaryProvider {

    private final SysDictMapper sysDictMapper;
    private final LoadingCache<String, List<DictItem>> cache = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(5))
            .build(type -> sysDictMapper.selectItems(type));

    // 构造器省略

    @Override
    public List<DictItem> items(String type) {
        return cache.get(type);
    }
}
```

存在多个来源时按 Bean 顺序（`@Order`）依次查询，第一个返回非空结果的生效；枚举字典也是其中一个来源。

## Excel 导入导出与模板联动

引入 `chaos-excel-starter` 后，`ChaosExcelAutoConfiguration` 会将统一的 `DictionaryProvider` 自动桥接到 Excel 读写引擎中，在导入导出行模型字段上声明 `@ExcelColumn(dictType = "...")` 即可双向复用同一套字典（无需维护两份映射）：

```java
public class CustomerExcelRow {
    @ExcelColumn(value = "客户名称", index = 0)
    private String name;

    @ExcelColumn(value = "客户状态", index = 1, dictType = "crm_customer_status")
    private String status;
}
```

- **导出**：自动将编码（如 `ACTIVE`）翻译为字典展示文案（如 `正常`）写入单元格；
- **导入**：自动将用户填写或下拉选择的文案（如 `正常`）反查为字典编码（如 `ACTIVE`）写回字段，不匹配任何有效字典项时自动记录行级校验错误并写入错误报告；
- **导入模板生成**：调用 `ExcelExports.writeTemplate(...)` 时，若该列未手工硬编码 `dropdownOptions`，自动从 `DictionaryProvider` 拉取当前有效字典项生成 Excel 数据有效性下拉菜单。

## 边界

- `@Dict` 只处理响应 JSON（Servlet 应用）；HTTP 入参中的编码按原值接收，校验合法性用 Bean Validation 或业务校验。
- 多语言文案不在字典中处理；需要多语言时由 `DictionaryProvider` 实现按 `LocaleContextHolder` 返回对应文案。
- 枚举类名写错、不是 `DictEnum` 或编码重复时启动失败。

## 示例

`chaos-examples/example-crm` 的客户状态：`CustomerStatus` 实现 `DictEnum` 并在 `chaos.web.dict.enums` 登记为 `crm_customer_status`，`CustomerVO.status` 标注 `@Dict`，响应中追加 `statusLabel`。
