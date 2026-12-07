# 字典与枚举翻译

接口返回状态、类型等编码时，自动追加对应的文案字段，前端不必维护一份“编码 → 文案”的映射；需要下拉选项时调用字典接口获取。

## 组成

| 类型 | 模块 | 说明 |
| --- | --- | --- |
| `@Dict` | chaos-core（`com.chaos.core.dict`） | 标注字段取值是某个字典的编码 |
| `DictionaryProvider` | chaos-core | 字典来源 SPI |
| `DictEnum` / `EnumDictionaryProvider` | chaos-core | 枚举字典，在配置中登记 |
| `DictJacksonModule` | chaos-web | 响应 JSON 中为 `@Dict` 字段追加 `<字段名>Label` |
| `DictionaryController` | chaos-web | `GET /api/dicts/items?type=`，默认关闭 |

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

## 边界

- 只处理响应 JSON（Servlet 应用）；入参中的编码按原值接收，校验合法性用 Bean Validation 或业务校验。
- 多语言文案不在字典中处理；需要多语言时由 `DictionaryProvider` 实现按 `LocaleContextHolder` 返回对应文案。
- 枚举类名写错、不是 `DictEnum` 或编码重复时启动失败。

## 示例

`chaos-examples/example-crm` 的客户状态：`CustomerStatus` 实现 `DictEnum` 并在 `chaos.web.dict.enums` 登记为 `crm_customer_status`，`CustomerVO.status` 标注 `@Dict`，响应中追加 `statusLabel`。
