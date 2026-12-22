package com.chaos.autoconfigure.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.chaos.autoconfigure.mq.ChaosMqAutoConfiguration;
import com.chaos.autoconfigure.mq.ChaosMqOutboxAutoConfiguration;
import com.chaos.autoconfigure.process.ChaosProcessAutoConfiguration;
import com.chaos.autoconfigure.redis.ChaosRedisAutoConfiguration;
import com.chaos.core.dict.Dict;
import com.chaos.core.sensitive.Sensitive;
import com.chaos.core.sensitive.SensitiveStrategy;
import com.chaos.mq.reliable.OutboxMessageRepository;
import com.chaos.process.jdbc.JdbcProcessStore;
import com.chaos.redis.json.RedisJsonOperations;
import com.chaos.web.config.JacksonCustomizer;
import com.chaos.web.config.SafeLongSerializer;
import com.chaos.web.dict.DictJacksonModule;
import com.chaos.web.reactive.jackson.ReactiveJacksonCustomizer;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;

/**
 * 落库与写 Redis 的 JSON 必须保留原值，HTTP 响应用的映射器行为不变。
 */
class StorageJsonTest {

    private static final long SNOWFLAKE_ID = 1934567890123456789L;

    private static final Payload PAYLOAD = new Payload(SNOWFLAKE_ID, "13812341234", "vip");

    private static final String RAW = "{\"id\":1934567890123456789,\"phone\":\"13812341234\",\"level\":\"vip\"}";

    @Test
    void outboxShouldStoreRawValues() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        ChaosMqAutoConfiguration.class, ChaosMqOutboxAutoConfiguration.class))
                .withPropertyValues("chaos.mq.outbox.dispatcher.initial-delay=1h")
                .withBean(JsonMapper.class, StorageJsonTest::servletMapper)
                .withBean(JdbcOperations.class, () -> mock(JdbcOperations.class))
                .run(context -> assertStoresRawValues(
                        context.getBean(OutboxMessageRepository.class), "objectMapper"));
    }

    @Test
    void processStoreShouldStoreRawValues() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ChaosProcessAutoConfiguration.class))
                .withPropertyValues("chaos.process.engine=jdbc")
                .withBean(JsonMapper.class, StorageJsonTest::servletMapper)
                .withBean(JdbcOperations.class, () -> mock(JdbcOperations.class))
                .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class))
                .run(context -> assertStoresRawValues(context.getBean(JdbcProcessStore.class), "mapper"));
    }

    @Test
    void redisJsonShouldStoreRawValues() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ChaosRedisAutoConfiguration.class))
                .withBean(JsonMapper.class, StorageJsonTest::reactiveMapper)
                .withBean(StringRedisTemplate.class, () -> mock(StringRedisTemplate.class))
                .run(context -> assertStoresRawValues(context.getBean(RedisJsonOperations.class), "objectMapper"));
    }

    @Test
    void responseMappersShouldStillMaskAndProtectLongs() {
        assertThat(servletMapper().writeValueAsString(PAYLOAD))
                .contains("\"1934567890123456789\"", "138****1234", "levelLabel").doesNotContain("13812341234");
        assertThat(reactiveMapper().writeValueAsString(PAYLOAD))
                .contains("\"1934567890123456789\"", "138****1234").doesNotContain("13812341234");
    }

    private static void assertStoresRawValues(Object component, String mapperField) {
        ObjectMapper mapper = (ObjectMapper) ReflectionTestUtils.getField(component, mapperField);
        String json = mapper.writeValueAsString(PAYLOAD);
        assertThat(json).isEqualTo(RAW);
        assertThat(mapper.readValue(json, Payload.class)).isEqualTo(PAYLOAD);
    }

    private static JsonMapper servletMapper() {
        JsonMapper.Builder builder = JsonMapper.builder();
        new JacksonCustomizer().customize(builder);
        SafeLongSerializer safeLong = new SafeLongSerializer();
        return builder
                .addModule(new SimpleModule("safe-long")
                        .addSerializer(Long.class, safeLong).addSerializer(Long.TYPE, safeLong))
                .addModule(new DictJacksonModule(type -> List.of()))
                .build();
    }

    private static JsonMapper reactiveMapper() {
        JsonMapper.Builder builder = JsonMapper.builder();
        new ReactiveJacksonCustomizer().customize(builder);
        return builder.build();
    }

    record Payload(long id, @Sensitive(SensitiveStrategy.MOBILE) String phone, @Dict("level") String level) {
    }
}
