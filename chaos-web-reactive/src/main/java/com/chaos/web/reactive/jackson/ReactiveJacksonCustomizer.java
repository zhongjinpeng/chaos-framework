package com.chaos.web.reactive.jackson;

import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.core.Ordered;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;

/**
 * WebFlux 响应式栈 Jackson 统一序列化定制器：注册 {@code @Sensitive} 自动脱敏、大 {@code Long} 精度保护，
 * 并确保日期以 ISO 字符串输出（Jackson 3 已内置 Java 时间类型支持）。
 *
 * <p>只通过 {@link JsonMapper.Builder#addModule} 追加模块，保留 Spring Boot 自动发现与用户自定义模块。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ReactiveJacksonCustomizer implements JsonMapperBuilderCustomizer, Ordered {

    private final boolean longToString;

    /**
     * 创建定制器，默认开启大 {@code Long} 字符串保护。
     */
    public ReactiveJacksonCustomizer() {
        this(true);
    }

    /**
     * 创建定制器。
     *
     * @param longToString 是否将超出 JS 安全整数范围的 {@code Long} 序列化为字符串
     */
    public ReactiveJacksonCustomizer(boolean longToString) {
        this.longToString = longToString;
    }

    @Override
    public void customize(JsonMapper.Builder builder) {
        builder.addModule(ReactiveSensitiveJacksonSerializer.module());
        builder.disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS);
        if (longToString) {
            ReactiveSafeLongSerializer serializer = new ReactiveSafeLongSerializer();
            SimpleModule safeLong = new SimpleModule("chaos-reactive-safe-long");
            safeLong.addSerializer(Long.class, serializer);
            safeLong.addSerializer(Long.TYPE, serializer);
            builder.addModule(safeLong);
        }
    }

    @Override
    public int getOrder() {
        return 10;
    }
}
