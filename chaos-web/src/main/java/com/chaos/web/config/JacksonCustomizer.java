package com.chaos.web.config;

import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.core.Ordered;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Jackson 序列化配置定制器。
 *
 * <p>只通过 {@link JsonMapper.Builder#addModule} 追加模块，不替换 Spring Boot 已注册的模块、
 * {@code @JacksonComponent}、{@code @JacksonMixin} 与用户自定义 {@code JacksonModule} Bean。
 * Jackson 3 已内置 Java 时间类型支持，无需再注册 {@code JavaTimeModule}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class JacksonCustomizer implements JsonMapperBuilderCustomizer, Ordered {

    /**
     * 追加 {@code @Sensitive} 脱敏模块，并确保日期以 ISO 字符串而非时间戳输出。
     */
    @Override
    public void customize(JsonMapper.Builder builder) {
        builder.addModule(SensitiveJacksonSerializer.module());
        builder.disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    /**
     * 在 Boot 标准定制器（order=0）之后执行，只追加配置而不覆盖用户显式设置。
     */
    @Override
    public int getOrder() {
        return 10;
    }
}
