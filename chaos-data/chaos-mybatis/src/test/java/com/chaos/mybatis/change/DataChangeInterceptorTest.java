package com.chaos.mybatis.change;

import static org.assertj.core.api.Assertions.assertThat;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.OptimisticLockerInnerInterceptor;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.chaos.core.change.DataChange;
import com.chaos.core.change.DataChangeRecorder;
import com.chaos.core.change.TrackChanges;
import com.chaos.core.sensitive.Sensitive;
import com.chaos.core.sensitive.SensitiveStrategy;
import com.chaos.mybatis.crypto.BlindIndex;
import com.chaos.mybatis.crypto.BlindIndexMybatisInterceptor;
import com.chaos.mybatis.crypto.EncryptedStringTypeHandler;
import com.chaos.mybatis.crypto.FieldEncryptor;
import com.chaos.mybatis.crypto.FieldEncryptors;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.executor.BatchExecutor;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.session.ExecutorType;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * {@link DataChangeInterceptor} 测试：真实 MyBatis-Plus + H2。
 *
 * @author Michael
 * @since 1.0.0
 */
class DataChangeInterceptorTest {

    private SqlSession session;

    private SqlSessionFactory factory;

    private ProductMapper productMapper;

    private CustomerAccountMapper customerMapper;

    @BeforeEach
    void setUp() throws Exception {
        byte[] aesKey = new byte[32];
        Arrays.fill(aesKey, (byte) 7);
        byte[] blindKey = new byte[32];
        Arrays.fill(blindKey, (byte) 9);
        FieldEncryptor encryptor = new FieldEncryptor(Map.of("k1", aesKey), "k1", blindKey, false);
        FieldEncryptors.install(encryptor);

        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:change_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("create table product (id bigint auto_increment primary key,"
                + " name varchar(64), price decimal(10, 2), remark varchar(128), version int, deleted int default 0)");
        jdbc.execute("create table customer_account (id bigint auto_increment primary key,"
                + " username varchar(64), mobile varchar(256), mobile_index varchar(128),"
                + " email varchar(128), api_secret varchar(128), deleted int default 0)");

        MybatisSqlSessionFactoryBean factoryBean = new MybatisSqlSessionFactoryBean();
        factoryBean.setDataSource(dataSource);
        MybatisPlusInterceptor mybatisPlusInterceptor = new MybatisPlusInterceptor();
        mybatisPlusInterceptor.addInnerInterceptor(new OptimisticLockerInnerInterceptor());
        factoryBean.setPlugins(new Interceptor[]{
                mybatisPlusInterceptor,
                new BlindIndexMybatisInterceptor(encryptor),
                new DataChangeInterceptor()
        });
        factory = factoryBean.getObject();
        factory.getConfiguration().addMapper(ProductMapper.class);
        factory.getConfiguration().addMapper(CustomerAccountMapper.class);
        session = factory.openSession(true);
        productMapper = session.getMapper(ProductMapper.class);
        customerMapper = session.getMapper(CustomerAccountMapper.class);
    }

    @AfterEach
    void tearDown() {
        FieldEncryptors.install(null);
        session.close();
    }

    @Test
    void shouldRecordCreateUpdateAndDeleteInsideScope() {
        List<DataChange> changes;
        try (DataChangeRecorder.Scope scope = DataChangeRecorder.open()) {
            ProductEntity product = new ProductEntity();
            product.setName("键盘");
            product.setPrice(new BigDecimal("99.00"));
            product.setVersion(0);
            productMapper.insert(product);

            ProductEntity update = productMapper.selectById(product.getId());
            update.setPrice(new BigDecimal("89.50"));
            productMapper.updateById(update);

            productMapper.deleteById(product.getId());
            changes = scope.changes();
        }

        assertThat(changes).extracting(DataChange::type)
                .containsExactly(DataChange.Type.CREATE, DataChange.Type.UPDATE, DataChange.Type.DELETE);
        assertThat(changes.get(0).entity()).isEqualTo("商品");
        assertThat(changes.get(1).fields()).singleElement().satisfies(field -> {
            assertThat(field.field()).isEqualTo("price");
            assertThat(field.before()).isEqualTo("99.00");
            assertThat(field.after()).isEqualTo("89.50");
        });
        assertThat(changes.get(2).fields()).extracting(DataChange.FieldChange::field).contains("name", "price")
                .doesNotContain("version", "deleted");
    }

    /**
     * BATCH 执行器的 update 返回负数哨兵值 BATCH_UPDATE_RETURN_VALUE，不能被当作“未影响行”而丢弃 UPDATE 变更记录。
     */
    @Test
    void shouldRecordUpdateAndDeleteWithBatchExecutor() {
        ProductEntity product = new ProductEntity();
        product.setName("鼠标");
        product.setPrice(new BigDecimal("50.00"));
        product.setVersion(0);
        productMapper.insert(product);

        List<DataChange> changes;
        try (SqlSession batchSession = factory.openSession(ExecutorType.BATCH, false);
                DataChangeRecorder.Scope scope = DataChangeRecorder.open()) {
            ProductMapper batchMapper = batchSession.getMapper(ProductMapper.class);
            ProductEntity update = batchMapper.selectById(product.getId());
            update.setPrice(new BigDecimal("45.00"));
            assertThat(batchMapper.updateById(update)).isEqualTo(BatchExecutor.BATCH_UPDATE_RETURN_VALUE);
            batchMapper.deleteById(product.getId());
            batchSession.flushStatements();
            batchSession.commit();
            changes = scope.changes();
        }

        assertThat(changes).extracting(DataChange::type)
                .containsExactly(DataChange.Type.UPDATE, DataChange.Type.DELETE);
        assertThat(changes.get(0).fields()).singleElement().satisfies(field -> {
            assertThat(field.field()).isEqualTo("price");
            assertThat(field.before()).isEqualTo("50.00");
            assertThat(field.after()).isEqualTo("45.00");
        });
    }

    @Test
    void shouldMaskSensitiveEncryptedAndKeywordFieldsAndIgnoreBlindIndex() {
        List<DataChange> changes;
        try (DataChangeRecorder.Scope scope = DataChangeRecorder.open()) {
            CustomerAccountEntity customer = new CustomerAccountEntity();
            customer.setUsername("alice");
            customer.setMobile("13800138000");
            customer.setEmail("alice@example.com");
            customer.setApiSecret("sk-live-secret-123");
            customerMapper.insert(customer);

            CustomerAccountEntity loaded = customerMapper.selectById(customer.getId());
            loaded.setMobile("13900139000");
            loaded.setEmail("new@example.com");
            loaded.setApiSecret("sk-live-secret-456");
            customerMapper.updateById(loaded);

            changes = scope.changes();
        }

        assertThat(changes).hasSize(2);
        DataChange created = changes.get(0);
        assertThat(created.fields()).extracting(DataChange.FieldChange::field)
                .containsExactlyInAnyOrder("username", "mobile", "email", "apiSecret")
                .doesNotContain("mobileIndex");
        for (DataChange.FieldChange fc : created.fields()) {
            if (!"username".equals(fc.field())) {
                assertThat(fc.before()).isNull();
                assertThat(fc.after()).isEqualTo("******");
            }
        }

        DataChange updated = changes.get(1);
        assertThat(updated.fields()).hasSize(3);
        for (DataChange.FieldChange fc : updated.fields()) {
            assertThat(fc.before()).isEqualTo("******");
            assertThat(fc.after()).isEqualTo("******");
        }
        String serialized = updated.toString() + created.toString();
        assertThat(serialized)
                .doesNotContain("13800138000")
                .doesNotContain("13900139000")
                .doesNotContain("alice@example.com")
                .doesNotContain("sk-live-secret");
    }

    @Test
    void shouldRecordExplicitNullClearWithAlwaysStrategyAndCaptureBatchDeletes() {
        ProductEntity p1 = new ProductEntity();
        p1.setName("耳机");
        p1.setPrice(new BigDecimal("199.00"));
        p1.setRemark("首发赠品");
        p1.setVersion(0);
        productMapper.insert(p1);

        ProductEntity p2 = new ProductEntity();
        p2.setName("音箱");
        p2.setPrice(new BigDecimal("299.00"));
        p2.setVersion(0);
        productMapper.insert(p2);

        List<DataChange> changes;
        try (DataChangeRecorder.Scope scope = DataChangeRecorder.open()) {
            ProductEntity clearRemark = productMapper.selectById(p1.getId());
            clearRemark.setRemark(null);
            productMapper.updateById(clearRemark);

            productMapper.deleteByIds(List.of(p1.getId(), p2.getId()));
            changes = scope.changes();
        }

        assertThat(changes).hasSize(3);
        assertThat(changes.get(0).type()).isEqualTo(DataChange.Type.UPDATE);
        assertThat(changes.get(0).fields()).singleElement().satisfies(fc -> {
            assertThat(fc.field()).isEqualTo("remark");
            assertThat(fc.before()).isEqualTo("首发赠品");
            assertThat(fc.after()).isNull();
        });
        assertThat(changes.get(1).type()).isEqualTo(DataChange.Type.DELETE);
        assertThat(changes.get(2).type()).isEqualTo(DataChange.Type.DELETE);
        assertThat(List.of(changes.get(1).entityId(), changes.get(2).entityId()))
                .containsExactlyInAnyOrder(String.valueOf(p1.getId()), String.valueOf(p2.getId()));
    }

    @Test
    void shouldNotRecordOrQueryOutsideScope() {
        ProductEntity product = new ProductEntity();
        product.setName("鼠标");
        product.setVersion(0);
        productMapper.insert(product);

        assertThat(DataChangeRecorder.active()).isFalse();
    }

    @Test
    void unchangedValuesShouldNotProduceAnUpdateRecord() {
        ProductEntity product = new ProductEntity();
        product.setName("显示器");
        product.setPrice(new BigDecimal("1000"));
        product.setVersion(0);
        productMapper.insert(product);
        try (DataChangeRecorder.Scope scope = DataChangeRecorder.open()) {
            ProductEntity same = productMapper.selectById(product.getId());
            same.setPrice(new BigDecimal("1000.00"));
            productMapper.updateById(same);
            assertThat(scope.changes()).isEmpty();
        }
    }

    @TrackChanges("商品")
    @TableName("product")
    public static class ProductEntity {

        @TableId(type = IdType.AUTO)
        private Long id;

        private String name;

        private BigDecimal price;

        @TableField(updateStrategy = FieldStrategy.ALWAYS)
        private String remark;

        @Version
        private Integer version;

        @TableLogic
        private Integer deleted;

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

        public BigDecimal getPrice() {
            return price;
        }

        public void setPrice(BigDecimal price) {
            this.price = price;
        }

        public String getRemark() {
            return remark;
        }

        public void setRemark(String remark) {
            this.remark = remark;
        }

        public Integer getVersion() {
            return version;
        }

        public void setVersion(Integer version) {
            this.version = version;
        }

        public Integer getDeleted() {
            return deleted;
        }

        public void setDeleted(Integer deleted) {
            this.deleted = deleted;
        }
    }

    @TrackChanges("客户账户")
    @TableName(value = "customer_account", autoResultMap = true)
    public static class CustomerAccountEntity {

        @TableId(type = IdType.AUTO)
        private Long id;

        private String username;

        @TableField(typeHandler = EncryptedStringTypeHandler.class)
        private String mobile;

        @BlindIndex(sourceField = "mobile")
        private String mobileIndex;

        @Sensitive(SensitiveStrategy.EMAIL)
        private String email;

        private String apiSecret;

        @TableLogic
        private Integer deleted;

        public Long getId() {
            return id;
        }

        public void setId(Long id) {
            this.id = id;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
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

        public String getEmail() {
            return email;
        }

        public void setEmail(String email) {
            this.email = email;
        }

        public String getApiSecret() {
            return apiSecret;
        }

        public void setApiSecret(String apiSecret) {
            this.apiSecret = apiSecret;
        }

        public Integer getDeleted() {
            return deleted;
        }

        public void setDeleted(Integer deleted) {
            this.deleted = deleted;
        }
    }

    public interface ProductMapper extends BaseMapper<ProductEntity> {
    }

    public interface CustomerAccountMapper extends BaseMapper<CustomerAccountEntity> {
    }
}
