package com.chaos.web.reactive.jackson;

import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.core.Ordered;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.util.ClassUtils;

/**
 * WebFlux 响应式栈 Jackson 统一序列化定制器：注册 {@code @Sensitive} 自动脱敏、大 {@code Long} 精度保护与
 * {@code JavaTimeModule} 标准 ISO 时间格式（禁用时间戳输出）。
 *
 * <p>使用 {@link Jackson2ObjectMapperBuilder#modulesToInstall} 追加模块而非替换，保留 Spring Boot 自动发现与用户自定义模块。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ReactiveJacksonCustomizer implements Jackson2ObjectMapperBuilderCustomizer, Ordered {

    private static final boolean JSR310_PRESENT = ClassUtils.isPresent(
            "com.fasterxml.jackson.datatype.jsr310.JavaTimeModule",
            ReactiveJacksonCustomizer.class.getClassLoader());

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
    public void customize(Jackson2ObjectMapperBuilder builder) {
        builder.modulesToInstall(modules -> {
            if (JSR310_PRESENT) {
                Jsr310Installer.install(modules);
            }
            modules.add(ReactiveSensitiveJacksonSerializer.module());
        });
        builder.featuresToDisable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        if (longToString) {
            ReactiveSafeLongSerializer serializer = new ReactiveSafeLongSerializer();
            builder.serializerByType(Long.class, serializer)
                    .serializerByType(Long.TYPE, serializer);
        }
    }

    @Override
    public int getOrder() {
        return 10;
    }

    private static final class Jsr310Installer {

        private Jsr310Installer() {
        }

        static void install(java.util.List<com.fasterxml.jackson.databind.Module> modules) {
            modules.add(new JavaTimeModule());
        }
    }
}
