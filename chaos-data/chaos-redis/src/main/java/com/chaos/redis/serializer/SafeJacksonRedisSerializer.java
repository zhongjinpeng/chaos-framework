package com.chaos.redis.serializer;

import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.jsontype.BasicPolymorphicTypeValidator;
import com.fasterxml.jackson.databind.jsontype.PolymorphicTypeValidator;
import java.util.Set;
import org.springframework.data.redis.serializer.GenericJackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.data.redis.serializer.SerializationException;

/**
 * 带反序列化黑名单防护且原生支持 Java 21 {@code record} 与 JSR-310 时间类型的安全 Jackson Redis 序列化器。
 *
 * <p>替代默认的无过滤 {@code JdkSerializationRedisSerializer} 作为业务缓存与普通 {@code RedisTemplate} 的默认序列化策略，
 * 既使 Redis Value 具备人类可读与跨语言诊断能力，又阻断 JNDI / JDBC / 字节码模板等已知反序列化 RCE 利用链。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class SafeJacksonRedisSerializer implements RedisSerializer<Object> {

    private static final Set<String> DENIED_TYPE_PREFIXES = Set.of(
            "javax.naming.",
            "javax.sql.",
            "javax.management.",
            "javax.script.",
            "java.lang.Runtime",
            "java.lang.ProcessBuilder",
            "java.lang.ClassLoader",
            "com.sun.rowset.",
            "com.sun.org.apache.xalan.",
            "org.apache.xalan.",
            "org.springframework.jndi.",
            "org.springframework.beans.factory.config.PropertyPathFactoryBean",
            "com.zaxxer.hikari."
    );

    private final GenericJackson2JsonRedisSerializer delegate;

    /**
     * 使用默认安全加固的 {@link ObjectMapper} 创建序列化器。
     */
    public SafeJacksonRedisSerializer() {
        this(createSafeObjectMapper(null));
    }

    /**
     * 基于给定的基础 {@link ObjectMapper} 复制并加固创建序列化器（不污染传入实例）。
     *
     * @param baseMapper 基础映射器，可为 {@code null}
     */
    public SafeJacksonRedisSerializer(ObjectMapper baseMapper) {
        this.delegate = new GenericJackson2JsonRedisSerializer(createSafeObjectMapper(baseMapper));
    }

    @Override
    public byte[] serialize(Object value) throws SerializationException {
        return delegate.serialize(value);
    }

    @Override
    public Object deserialize(byte[] bytes) throws SerializationException {
        return delegate.deserialize(bytes);
    }

    static ObjectMapper createSafeObjectMapper(ObjectMapper base) {
        ObjectMapper mapper = base == null ? new ObjectMapper() : base.copy();
        mapper.findAndRegisterModules();
        mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        PolymorphicTypeValidator ptv = BasicPolymorphicTypeValidator.builder()
                .denyForExactBaseType(ClassLoader.class)
                .denyForExactBaseType(Runnable.class)
                .denyForExactBaseType(Thread.class)
                .allowIfSubType(new BasicPolymorphicTypeValidator.TypeMatcher() {
                    @Override
                    public boolean match(com.fasterxml.jackson.databind.cfg.MapperConfig<?> config, Class<?> clazz) {
                        return !isDeniedClass(clazz.getName());
                    }
                })
                .allowIfBaseType(new BasicPolymorphicTypeValidator.TypeMatcher() {
                    @Override
                    public boolean match(com.fasterxml.jackson.databind.cfg.MapperConfig<?> config, Class<?> clazz) {
                        return !isDeniedClass(clazz.getName());
                    }
                })
                .build();
        ObjectMapper.DefaultTypeResolverBuilder resolver = new RecordAwareTypeResolverBuilder(ptv);
        resolver.init(JsonTypeInfo.Id.CLASS, null);
        resolver.inclusion(JsonTypeInfo.As.PROPERTY);
        resolver.typeProperty("@class");
        mapper.setDefaultTyping(resolver);
        return mapper;
    }

    static boolean isDeniedClass(String className) {
        if (className == null) {
            return false;
        }
        for (String prefix : DENIED_TYPE_PREFIXES) {
            if (className.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 让 {@code final} 的 Java {@code record} 与普通业务对象均写入 {@code @class} 元信息，同时排除基础标量与枚举。
     */
    private static final class RecordAwareTypeResolverBuilder extends ObjectMapper.DefaultTypeResolverBuilder {

        private static final long serialVersionUID = 1L;

        private RecordAwareTypeResolverBuilder(PolymorphicTypeValidator validator) {
            super(ObjectMapper.DefaultTyping.NON_FINAL, validator);
        }

        @Override
        public boolean useForType(JavaType t) {
            if (t.isPrimitive()) {
                return false;
            }
            Class<?> raw = t.getRawClass();
            if (raw.isRecord()) {
                return true;
            }
            return super.useForType(t);
        }
    }
}
