package com.chaos.mybatis.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * {@link FieldEncryptor}、{@link EncryptedStringTypeHandler}、{@link BlindIndexMybatisInterceptor}
 * 与 {@link FieldReencryptionService} 单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class FieldEncryptorTest {

    private static final byte[] KEY_1 = key('1');

    private static final byte[] KEY_2 = key('2');

    private static final byte[] INDEX_KEY = key('i');

    @AfterEach
    void uninstall() {
        FieldEncryptors.install(null);
    }

    @Test
    void shouldEncryptWithRandomIvAndDecrypt() {
        FieldEncryptor encryptor = new FieldEncryptor(Map.of("k1", KEY_1), "k1", INDEX_KEY, false);

        String first = encryptor.encrypt("13800000000");
        String second = encryptor.encrypt("13800000000");

        assertThat(encryptor.primaryKeyId()).isEqualTo("k1");
        assertThat(encryptor.isEncryptedWithPrimaryKey(first)).isTrue();
        assertThat(first).startsWith("k1:").isNotEqualTo(second).doesNotContain("13800000000");
        assertThat(encryptor.decrypt(first)).isEqualTo("13800000000");
        assertThat(encryptor.encrypt(null)).isNull();
    }

    @Test
    void shouldDecryptOldKeyAfterRotation() {
        FieldEncryptor before = new FieldEncryptor(Map.of("k1", KEY_1), "k1", null, false);
        String oldCiphertext = before.encrypt("110101199001011234");

        FieldEncryptor after = new FieldEncryptor(Map.of("k1", KEY_1, "k2", KEY_2), "k2", null, false);

        assertThat(after.decrypt(oldCiphertext)).isEqualTo("110101199001011234");
        assertThat(after.encrypt("x")).startsWith("k2:");
    }

    @Test
    void shouldRejectTamperedCiphertextAndKeyIdSwap() {
        FieldEncryptor encryptor = new FieldEncryptor(Map.of("k1", KEY_1, "k2", KEY_1), "k1", null, false);
        String ciphertext = encryptor.encrypt("secret");
        char[] chars = ciphertext.toCharArray();
        // 改中间的字符：末尾字符可能只含 Base64 填充位，解码时会被忽略。
        int middle = 3 + (chars.length - 3) / 2;
        chars[middle] = chars[middle] == 'A' ? 'B' : 'A';

        assertThatThrownBy(() -> encryptor.decrypt(new String(chars))).isInstanceOf(IllegalStateException.class);
        // 同一把密钥挂在两个 keyId 下，替换前缀也会因附加认证数据不一致而失败。
        assertThatThrownBy(() -> encryptor.decrypt("k2" + ciphertext.substring(2)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void shouldReturnPlaintextOnlyWhenFallbackEnabled() {
        FieldEncryptor strict = new FieldEncryptor(Map.of("k1", KEY_1), "k1", null, false);
        FieldEncryptor migrating = new FieldEncryptor(Map.of("k1", KEY_1), "k1", null, true);

        assertThatThrownBy(() -> strict.decrypt("13800000000")).isInstanceOf(IllegalStateException.class);
        assertThat(migrating.decrypt("13800000000")).isEqualTo("13800000000");
    }

    @Test
    void blindIndexShouldBeDeterministicAndNormalized() {
        FieldEncryptor encryptor = new FieldEncryptor(Map.of("k1", KEY_1), "k1", INDEX_KEY, false);

        assertThat(encryptor.blindIndex(" User@Example.com ")).isEqualTo(encryptor.blindIndex("user@example.com"))
                .hasSize(64);
        assertThat(encryptor.blindIndex("a")).isNotEqualTo(encryptor.blindIndex("b"));
    }

    @Test
    void shouldValidateKeys() {
        assertThatThrownBy(() -> new FieldEncryptor(Map.of("k1", new byte[16]), "k1", null, false))
                .hasMessageContaining("32 bytes");
        assertThatThrownBy(() -> new FieldEncryptor(Map.of("k1", KEY_1), "k9", null, false))
                .hasMessageContaining("primary key id");
    }

    @Test
    void typeHandlerShouldStoreCiphertextAndReadPlaintext() throws Exception {
        FieldEncryptors.install(new FieldEncryptor(Map.of("k1", KEY_1), "k1", null, false));
        EncryptedStringTypeHandler handler = new EncryptedStringTypeHandler();
        try (Connection connection = DriverManager.getConnection("jdbc:h2:mem:crypto_" + UUID.randomUUID(), "sa", "")) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("create table customer (id int primary key, mobile varchar(256))");
            }
            try (PreparedStatement insert = connection.prepareStatement("insert into customer values (1, ?)")) {
                handler.setParameter(insert, 1, "13800000000", null);
                insert.executeUpdate();
            }
            try (Statement statement = connection.createStatement();
                    ResultSet raw = statement.executeQuery("select mobile from customer")) {
                raw.next();
                assertThat(raw.getString(1)).startsWith("k1:").doesNotContain("13800000000");
            }
            try (Statement statement = connection.createStatement();
                    ResultSet rows = statement.executeQuery("select mobile from customer")) {
                rows.next();
                assertThat(handler.getResult(rows, "mobile")).isEqualTo("13800000000");
            }
        }
    }

    @Test
    void blindIndexInterceptorShouldAutoPopulateOnInsertAndUpdateAndSupportExactLookup() throws Exception {
        FieldEncryptor encryptor = new FieldEncryptor(Map.of("k1", KEY_1), "k1", INDEX_KEY, false);
        FieldEncryptors.install(encryptor);

        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:blind_idx_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("create table customer_profile ("
                + "id bigint auto_increment primary key, "
                + "name varchar(64), "
                + "mobile varchar(256), "
                + "mobile_index varchar(128))");

        MybatisSqlSessionFactoryBean factoryBean = new MybatisSqlSessionFactoryBean();
        factoryBean.setDataSource(dataSource);
        factoryBean.setPlugins(new Interceptor[]{new BlindIndexMybatisInterceptor(encryptor)});
        SqlSessionFactory factory = factoryBean.getObject();
        factory.getConfiguration().addMapper(CustomerProfileMapper.class);

        try (SqlSession session = factory.openSession(true)) {
            CustomerProfileMapper mapper = session.getMapper(CustomerProfileMapper.class);

            CustomerProfileEntity created = new CustomerProfileEntity();
            created.setName("Alice");
            created.setMobile(" 13800138000 ");
            mapper.insert(created);

            assertThat(created.getMobileIndex()).isEqualTo(encryptor.blindIndex("13800138000"));
            String rawMobile = jdbc.queryForObject(
                    "select mobile from customer_profile where id = ?", String.class, created.getId());
            assertThat(rawMobile).startsWith("k1:").doesNotContain("13800138000");

            // 通过盲索引做等值查询并自动解密明文
            CustomerProfileEntity found = mapper.selectOne(
                    new QueryWrapper<CustomerProfileEntity>()
                            .eq("mobile_index", encryptor.blindIndex("13800138000")));
            assertThat(found).isNotNull();
            assertThat(found.getMobile()).isEqualTo(" 13800138000 ");

            // 更新手机号后盲索引自动重算
            found.setMobile("13900139000");
            mapper.updateById(found);
            assertThat(mapper.selectOne(new QueryWrapper<CustomerProfileEntity>()
                    .eq("mobile_index", encryptor.blindIndex("13800138000")))).isNull();
            CustomerProfileEntity updated = mapper.selectOne(new QueryWrapper<CustomerProfileEntity>()
                    .eq("mobile_index", encryptor.blindIndex("13900139000")));
            assertThat(updated).isNotNull();
            assertThat(updated.getMobile()).isEqualTo("13900139000");

            // 显式清空 ALWAYS 字段时盲索引同步清空
            updated.setMobile(null);
            mapper.updateById(updated);
            String clearedIndex = jdbc.queryForObject(
                    "select mobile_index from customer_profile where id = ?", String.class, updated.getId());
            assertThat(clearedIndex).isNull();
        }
    }

    @Test
    void fieldReencryptionServiceShouldRotateColdRowsInCursorBatchesAndAllowRetiringOldKey() {
        FieldEncryptor key1Encryptor = new FieldEncryptor(Map.of("k1", KEY_1), "k1", INDEX_KEY, false);
        FieldEncryptor rotatingEncryptor = new FieldEncryptor(
                Map.of("k1", KEY_1, "k2", KEY_2), "k2", INDEX_KEY, true);

        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:reencrypt_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("create table cold_customer ("
                + "id bigint primary key, "
                + "mobile varchar(256), "
                + "mobile_index varchar(128))");

        // 混合存量：k1 旧密文、历史未加密明文（无盲索引）、以及已是 k2 新密文且有盲索引的记录
        jdbc.update("insert into cold_customer values (?, ?, ?)",
                1L, key1Encryptor.encrypt("13800000001"), key1Encryptor.blindIndex("13800000001"));
        jdbc.update("insert into cold_customer values (?, ?, ?)",
                2L, "13800000002", null);
        jdbc.update("insert into cold_customer values (?, ?, ?)",
                3L, rotatingEncryptor.encrypt("13800000003"), rotatingEncryptor.blindIndex("13800000003"));
        jdbc.update("insert into cold_customer values (?, ?, ?)",
                4L, key1Encryptor.encrypt("13800000004"), null);
        jdbc.update("insert into cold_customer values (?, ?, ?)",
                5L, null, null);

        FieldReencryptionService service = new FieldReencryptionService(dataSource, rotatingEncryptor);
        FieldReencryptionService.ReencryptionResult firstPass = service.reencryptTable(
                FieldReencryptionService.ReencryptionSpec.withBlindIndexes(
                        "cold_customer", "id", List.of("mobile"), Map.of("mobile", "mobile_index"), 2));

        assertThat(firstPass.scannedRows()).isEqualTo(5L);
        assertThat(firstPass.updatedRows()).isEqualTo(3L);
        assertThat(firstPass.batches()).isEqualTo(3);

        // 二次重跑完全幂等，更新行数为 0
        FieldReencryptionService.ReencryptionResult secondPass = service.reencryptTable(
                FieldReencryptionService.ReencryptionSpec.withBlindIndexes(
                        "cold_customer", "id", List.of("mobile"), Map.of("mobile", "mobile_index"), 2));
        assertThat(secondPass.updatedRows()).isEqualTo(0L);

        // 下线旧密钥 k1 并关闭 plaintextFallback 后，所有非空数据仍能用纯 k2 正常解密且盲索引完整
        FieldEncryptor k2OnlyEncryptor = new FieldEncryptor(Map.of("k2", KEY_2), "k2", INDEX_KEY, false);
        for (int i = 1; i <= 4; i++) {
            Map<String, Object> row = jdbc.queryForMap("select mobile, mobile_index from cold_customer where id = ?", (long) i);
            String storedCipher = (String) row.get("MOBILE");
            String storedIdx = (String) row.get("MOBILE_INDEX");
            String expectedPlain = "1380000000" + i;
            assertThat(storedCipher).startsWith("k2:");
            assertThat(k2OnlyEncryptor.decrypt(storedCipher)).isEqualTo(expectedPlain);
            assertThat(storedIdx).isEqualTo(k2OnlyEncryptor.blindIndex(expectedPlain));
        }

        assertThatThrownBy(() -> FieldReencryptionService.ReencryptionSpec.of(
                "bad;drop table x", "id", List.of("mobile"), 10))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 通过 UpdateWrapper / LambdaUpdateWrapper 直接 set 源字段时盲索引必须同步重算；无法识别取值的原生 setSql 直接拒绝。
     */
    @Test
    void blindIndexInterceptorShouldRecomputeOnWrapperUpdates() throws Exception {
        FieldEncryptor encryptor = new FieldEncryptor(Map.of("k1", KEY_1), "k1", INDEX_KEY, false);
        FieldEncryptors.install(encryptor);

        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:blind_idx_wrapper_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("create table customer_profile ("
                + "id bigint auto_increment primary key, "
                + "name varchar(64), "
                + "mobile varchar(256), "
                + "mobile_index varchar(128))");

        MybatisSqlSessionFactoryBean factoryBean = new MybatisSqlSessionFactoryBean();
        factoryBean.setDataSource(dataSource);
        factoryBean.setPlugins(new Interceptor[]{new BlindIndexMybatisInterceptor(encryptor)});
        SqlSessionFactory factory = factoryBean.getObject();
        factory.getConfiguration().addMapper(CustomerProfileMapper.class);
        String encrypted = "typeHandler=" + EncryptedStringTypeHandler.class.getName();

        try (SqlSession session = factory.openSession(true)) {
            CustomerProfileMapper mapper = session.getMapper(CustomerProfileMapper.class);
            CustomerProfileEntity created = new CustomerProfileEntity();
            created.setName("Alice");
            created.setMobile("13800138000");
            mapper.insert(created);
            Long id = created.getId();

            mapper.update(null, new UpdateWrapper<CustomerProfileEntity>()
                    .set("name", "Alice2")
                    .set("mobile", "13700137000", encrypted)
                    .eq("id", id));
            assertThat(jdbc.queryForObject("select mobile_index from customer_profile where id = ?", String.class, id))
                    .isEqualTo(encryptor.blindIndex("13700137000"));

            mapper.update(new LambdaUpdateWrapper<CustomerProfileEntity>()
                    .set(CustomerProfileEntity::getMobile, "13600136000", encrypted)
                    .eq(CustomerProfileEntity::getId, id));
            assertThat(jdbc.queryForObject("select mobile_index from customer_profile where id = ?", String.class, id))
                    .isEqualTo(encryptor.blindIndex("13600136000"));
            assertThat(mapper.selectById(id).getMobile()).isEqualTo("13600136000");

            // 预先加密后的密文也应按明文计算盲索引
            mapper.update(null, new UpdateWrapper<CustomerProfileEntity>()
                    .set("mobile", encryptor.encrypt("13500135000"))
                    .eq("id", id));
            assertThat(jdbc.queryForObject("select mobile_index from customer_profile where id = ?", String.class, id))
                    .isEqualTo(encryptor.blindIndex("13500135000"));

            mapper.update(null, new UpdateWrapper<CustomerProfileEntity>().set("mobile", null).eq("id", id));
            assertThat(jdbc.queryForObject("select mobile_index from customer_profile where id = ?", String.class, id))
                    .isNull();

            assertThatThrownBy(() -> mapper.update(null, new UpdateWrapper<CustomerProfileEntity>()
                    .setSql("mobile = name")
                    .eq("id", id)))
                    .hasRootCauseInstanceOf(IllegalStateException.class)
                    .rootCause().hasMessageContaining("mobile");

            // 不涉及盲索引源字段的 wrapper 更新不受影响
            mapper.update(null, new UpdateWrapper<CustomerProfileEntity>().setSql("name = 'Bob'").eq("id", id));
            assertThat(mapper.selectById(id).getName()).isEqualTo("Bob");
        }
    }

    @Test
    void typeHandlerShouldExplainMissingConfiguration() {
        assertThatThrownBy(FieldEncryptors::current).hasMessageContaining("chaos.mybatis.encryption.enabled");
    }

    private static byte[] key(char fill) {
        byte[] key = new byte[32];
        Arrays.fill(key, (byte) fill);
        return key;
    }

    @TableName(value = "customer_profile", autoResultMap = true)
    public static class CustomerProfileEntity {

        @TableId(type = IdType.AUTO)
        private Long id;

        private String name;

        @TableField(typeHandler = EncryptedStringTypeHandler.class, updateStrategy = FieldStrategy.ALWAYS)
        private String mobile;

        @BlindIndex(sourceField = "mobile")
        @TableField(updateStrategy = FieldStrategy.ALWAYS)
        private String mobileIndex;

        public Long getId() {
            return id;
        }

        public void setId(Long id) {
            this.id = id;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getMobile() {
            return mobile;
        }

        public void setMobile(String mobile) {
            this.mobile = mobile;
        }

        public String getMobileIndex() {
            return mobileIndex;
        }

        public void setMobileIndex(String mobileIndex) {
            this.mobileIndex = mobileIndex;
        }
    }

    public interface CustomerProfileMapper extends BaseMapper<CustomerProfileEntity> {
    }
}
