package com.chaos.mybatis.change;

import static org.assertj.core.api.Assertions.assertThat;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.chaos.core.change.DataChange;
import com.chaos.core.change.DataChangeRecorder;
import com.chaos.core.change.TrackChanges;
import com.chaos.mybatis.crypto.EncryptedStringTypeHandler;
import com.chaos.mybatis.crypto.FieldEncryptor;
import com.chaos.mybatis.crypto.FieldEncryptors;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * MySQL 上的数据变更记录与字段加密：变更记录读取旧值、加密列存密文、实体读取时解密。
 *
 * @author Michael
 * @since 1.0.0
 */
@Testcontainers
class DataChangeMySqlIT {

    @Container
    private static final MySQLContainer<?> MYSQL = new MySQLContainer<>(DockerImageName.parse("mysql:8.4"))
            .withDatabaseName("chaos_it");

    @Test
    void shouldRecordChangesAndEncryptColumns() throws Exception {
        FieldEncryptors.install(new FieldEncryptor(Map.of("k1", new byte[32]), "k1", null, false));
        DataSource dataSource = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.execute("create table customer (id bigint auto_increment primary key, name varchar(64),"
                + " mobile varchar(128))");
        MybatisSqlSessionFactoryBean factoryBean = new MybatisSqlSessionFactoryBean();
        factoryBean.setDataSource(dataSource);
        factoryBean.setPlugins(new Interceptor[] {new MybatisPlusInterceptor(), new DataChangeInterceptor()});
        SqlSessionFactory factory = factoryBean.getObject();
        factory.getConfiguration().addMapper(CustomerMapper.class);
        try (SqlSession session = factory.openSession(true)) {
            CustomerMapper customerMapper = session.getMapper(CustomerMapper.class);
            List<DataChange> changes;
            try (DataChangeRecorder.Scope scope = DataChangeRecorder.open()) {
                CustomerEntity customer = new CustomerEntity();
                customer.setName("张三");
                customer.setMobile("13800000000");
                customerMapper.insert(customer);
                CustomerEntity loaded = customerMapper.selectById(customer.getId());
                loaded.setName("张三丰");
                customerMapper.updateById(loaded);
                changes = scope.changes();
                assertThat(loaded.getMobile()).isEqualTo("13800000000");
            }
            assertThat(changes).extracting(DataChange::type).containsExactly(DataChange.Type.CREATE, DataChange.Type.UPDATE);
            assertThat(changes.get(1).fields()).extracting(DataChange.FieldChange::field).containsExactly("name");
            assertThat(jdbcTemplate.queryForObject("select mobile from customer", String.class))
                    .startsWith("k1:").doesNotContain("13800000000");
        } finally {
            FieldEncryptors.install(null);
        }
    }

    @TrackChanges("客户")
    @TableName(value = "customer", autoResultMap = true)
    public static class CustomerEntity {

        @TableId(type = IdType.AUTO)
        private Long id;

        private String name;

        @TableField(typeHandler = EncryptedStringTypeHandler.class)
        private String mobile;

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
    }

    public interface CustomerMapper extends BaseMapper<CustomerEntity> {
    }
}
