# 数据库字段加密、盲索引与密钥轮换重加密

手机号、身份证号、银行卡号等高敏字段在数据库中以 AES-256-GCM 密文存储，应用读写时自动加解密；按密文字段做等值检索时由 `@BlindIndex` 自动维护 HMAC-SHA256 盲索引列；密钥定期轮换或存量明文迁移时使用 `FieldReencryptionService` 按主键游标分批重加密。

## 组成（`chaos-mybatis`，包 `com.chaos.mybatis.crypto`）

| 类型 | 说明 |
| --- | --- |
| `FieldEncryptor` | AES-256-GCM 加解密（每次随机 12 字节 IV，密文携带 `keyId` 前缀支持多版本密钥并存解密）与 HMAC-SHA256 盲索引（NFKC 规范化 + 去首尾空白 + 小写） |
| `EncryptedStringTypeHandler` | MyBatis 类型处理器，写入加密、读取按密文头 `keyId` 自动选密钥解密 |
| `@BlindIndex` + `BlindIndexMybatisInterceptor` | **自动盲索引填充**：在实体盲索引字段声明 `@BlindIndex(sourceField = "...")`，`INSERT` / `UPDATE` 时由拦截器自动读取明文属性计算 HMAC 写入，免去手工赋值与遗漏风险 |
| `FieldReencryptionService` | **冷数据分批重加密与盲索引回填**：按主键游标流式扫描历史表，将旧密钥密文（或存量明文）重加密为当前主密钥并同步补算盲索引，幂等可中断续跑 |

> **与响应脱敏、变更审计的协同**：
> - 返回前端时的掩码展示（如 `138****1234`）在出参 VO/Response 字段上标注 `@Sensitive`（`com.chaos.core.sensitive`），由 `chaos-web` / `chaos-web-reactive` Jackson 序列化处理；
> - 实体同时开启 `@TrackChanges` 记录字段级数据变更时，`DataChangeInterceptor` 会**自动识别 `EncryptedStringTypeHandler`、`@BlindIndex` 与 `@Sensitive` 字段并统一掩码脱敏**，绝不把解密后的明文写入审计表。

## 配置

```yaml
chaos:
  mybatis:
    encryption:
      enabled: true
      primary-key-id: k2
      keys:
        k1: ${FIELD_KEY_K1}               # 旧密钥保留在 keys 中供存量数据平滑解密，重加密完成后再下线
        k2: ${FIELD_KEY_K2}               # 当前主密钥（openssl rand -base64 32），新写入统一使用 k2
      blind-index-key: ${FIELD_INDEX_KEY} # 至少 32 字节 Base64 HMAC 密钥；一旦投产使用不可更换
      plaintext-fallback: false           # 仅在存量明文迁移窗口期临时设为 true，迁移完立即关闭
```

密钥缺失、长度不足 32 字节或 `primary-key-id` 不在 `keys` 中时，应用启动直接失败。

## 使用

### 1. 实体声明加密列与 `@BlindIndex` 自动盲索引

实体类开启 `autoResultMap = true`（保证 MyBatis-Plus 单表查询同样走 `EncryptedStringTypeHandler` 解密），并在盲索引属性上标注 `@BlindIndex(sourceField = "mobile")`：

```java
@TableName(value = "crm_customer", autoResultMap = true)
public class CustomerEntity extends BaseEntity {

    @TableField(typeHandler = EncryptedStringTypeHandler.class)
    private String mobile;

    /** 手机号盲索引（CHAR(64)，建普通索引），INSERT/UPDATE 时由 BlindIndexMybatisInterceptor 自动填充。 */
    @BlindIndex(sourceField = "mobile")
    private String mobileHash;
}
```

业务写入或更新时**只需设置明文字段** `customer.setMobile(dto.mobile())`，`BlindIndexMybatisInterceptor` 会在 SQL 执行前自动计算并写入 `mobileHash`（源字段显式置空时同步清空盲索引）。

### 2. 按盲索引等值查询（Mapper XML）

自定义 XML 查询时，查询条件传入 `fieldEncryptor.blindIndex(rawMobile)` 比较盲索引列，并在 `<resultMap>` 中为加密列声明 `typeHandler`：

```xml
<resultMap id="customerMap" type="com.acme.crm.customer.entity.CustomerEntity">
    <result column="mobile" property="mobile" typeHandler="com.chaos.mybatis.crypto.EncryptedStringTypeHandler"/>
</resultMap>

<select id="selectByMobileHash" resultMap="customerMap">
    SELECT id, mobile, mobile_hash
    FROM crm_customer
    WHERE mobile_hash = #{mobileHash}
</select>
```

### 3. 密钥轮换与存量冷数据重加密（`FieldReencryptionService`）

当安全合规要求轮换数据加密密钥（如从 `k1` 轮换至 `k2`）或将历史明文列迁移为密文列时：

1. 在 `chaos.mybatis.encryption.keys` 中同时保留 `k1` 与 `k2`，将 `primary-key-id` 切为 `k2`（存量明文迁移场景额外临时开启 `plaintext-fallback: true`）；
2. 在低峰期运维任务或管理命令中调用自动装配的 `FieldReencryptionService` 按有序主键游标分批重加密：

```java
// 仅重加密密文列（已是 k2 加密的行自动跳过，支持中断后重跑）
FieldReencryptionService.ReencryptionResult result = fieldReencryptionService.reencryptTable(
        FieldReencryptionService.ReencryptionSpec.builder("crm_customer", "id")
                .encryptedColumn("mobile", "mobile_hash") // 同时重加密 mobile 并校验/回填 mobile_hash 盲索引
                .batchSize(500)
                .build());
```

3. 确认 `updatedRows == 0`（全表均已升级为 `k2` 密文）后，即可从配置中安全移除旧密钥 `k1`（及关闭 `plaintext-fallback`）。

## 列设计建议

| 列 | 推荐类型 | 说明 |
| --- | --- | --- |
| 加密列 | `VARCHAR`（长度约为明文 UTF-8 字节数 × 4/3 + 48） | 例如 11 位手机号推荐 `VARCHAR(128)`；每次加密随机 IV，密文不可直接建检索索引 |
| 盲索引列 | `CHAR(64)` | 十六进制 HMAC-SHA256 摘要，建普通 B-Tree 索引用于等值检索 |

## 边界

- 只支持字符串字段；加密列不支持数据库层 `LIKE` 模糊查询、范围查询和明文排序，盲索引仅用于等值匹配。
- `blind-index-key` 一旦投产使用不能更换（否则新旧 HMAC 值不一致无法命中索引），务必使用独立高熵密钥妥善保管。
- 密文被篡改或密钥不匹配时 AES-GCM 认证标签校验立即抛出异常，绝不静默返回损坏数据。
