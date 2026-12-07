# 数据库字段加密

手机号、身份证号、银行卡号等敏感字段在数据库中加密存储，应用读写时自动加解密；需要按这些字段查询时使用盲索引列。

## 组成（chaos-mybatis，包 `com.chaos.mybatis.crypto`）

| 类型 | 说明 |
| --- | --- |
| `FieldEncryptor` | AES-256-GCM 加解密（每次随机 IV，密文带 keyId）与 HMAC-SHA256 盲索引；自动装配为 Bean |
| `EncryptedStringTypeHandler` | MyBatis 类型处理器，写入加密、读取解密；只作用于显式声明的字段 |

返回给前端时的脱敏（如 `138****0000`）是另一件事：在 VO 字段上标注 `@Sensitive`（`com.chaos.core.sensitive`），由 chaos-web 序列化时处理；两者可以同时使用。

## 配置

```yaml
chaos:
  mybatis:
    encryption:
      enabled: true
      primary-key-id: k1
      keys:
        k1: ${FIELD_KEY_K1}              # openssl rand -base64 32
      blind-index-key: ${FIELD_INDEX_KEY} # 需要按加密字段查询时配置；一旦使用不能更换
```

密钥缺失、长度不对或 `primary-key-id` 不在 `keys` 中时启动失败。

## 使用

实体字段声明类型处理器，实体类开启 `autoResultMap`（否则查询结果不会解密）：

```java
@TableName(value = "crm_customer", autoResultMap = true)
public class CustomerEntity extends BaseEntity {

    @TableField(typeHandler = EncryptedStringTypeHandler.class)
    private String mobile;

    /** 手机号盲索引，用于等值查询，建普通索引。 */
    private String mobileHash;
}
```

写入时由业务代码计算盲索引（显式调用，不依赖自动填充）：

```java
customer.setMobile(command.mobile());
customer.setMobileHash(fieldEncryptor.blindIndex(command.mobile()));
```

Mapper XML 中按手机号查询，比较的是盲索引列；resultMap 中的加密列同样要指定类型处理器：

```xml
<resultMap id="customerMap" type="com.acme.crm.entity.CustomerEntity">
    <result column="mobile" property="mobile" typeHandler="com.chaos.mybatis.crypto.EncryptedStringTypeHandler"/>
</resultMap>

<select id="selectByMobileHash" resultMap="customerMap">
    select id, mobile from crm_customer where mobile_hash = #{mobileHash}
</select>
```

## 列设计

| 列 | 类型 | 说明 |
| --- | --- | --- |
| 加密列 | `VARCHAR`，长度约为明文 UTF-8 字节数 × 4/3 + 40 | 例如 11 位手机号用 `VARCHAR(80)`；不能建有意义的索引 |
| 盲索引列 | `CHAR(64)` | 十六进制 HMAC，建普通索引 |

## 边界

- 只支持字符串字段；加密列不能做模糊查询、范围查询和排序。盲索引只支持等值查询，比较前会做 NFKC 规范化、去首尾空白、转小写。
- 密钥轮换：新增 `keys.k2` 并把 `primary-key-id` 改为 `k2`，新写入用 `k2`，旧数据按密文前缀用 `k1` 解密，更新时自然转为 `k2`。
  全部数据重写前不能删除 `k1`。盲索引密钥不支持轮换。
- 存量明文迁移：临时开启 `plaintext-fallback: true`（非密文格式的值原样返回），用批处理逐行读取后写回（写回即加密），完成后关闭。
- 密文被篡改或使用了错误的密钥时解密直接失败，不会返回错误的明文。
