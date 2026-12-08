package com.chaos.redis.serializer;

import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.jsontype.BasicPolymorphicTypeValidator;
import com.fasterxml.jackson.databind.jsontype.PolymorphicTypeValidator;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import org.springframework.data.redis.serializer.GenericJackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.data.redis.serializer.SerializationException;

/**
 * 带反序列化白名单 + 危险类黑名单双层防护、原生支持 Java 21 {@code record} 与 JSR-310 时间类型的安全 Jackson Redis 序列化器。
 *
 * <p>替代默认的无过滤 {@code JdkSerializationRedisSerializer} 作为业务缓存与普通 {@code RedisTemplate} 的默认序列化策略，
 * 既使 Redis Value 具备人类可读与跨语言诊断能力，又基于显式包前缀白名单阻断未知 Gadget / JNDI / JDBC 反序列化 RCE 利用链。</p>
 *
 * <p>默认允许 JDK 安全值类型（{@code java.lang.*}、{@code java.util.*}、{@code java.time.*}、{@code java.math.*}、
 * {@code java.net.URI}/{@code java.net.URL}）、框架包（{@code com.chaos.*}）与 Spring 缓存空值哨兵；
 * 业务方自有包可通过构造函数或 {@code chaos.redis.serializer.allowed-packages} 显式加入白名单。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class SafeJacksonRedisSerializer implements RedisSerializer<Object> {

    private static final Set<String> DEFAULT_ALLOWED_PREFIXES = Set.of(
            "java.lang.",
            "java.util.",
            "java.time.",
            "java.math.",
            "java.net.URI",
            "java.net.URL",
            "com.chaos.",
            "org.springframework.cache.support.NullValue",
            "org.springframework.data.domain."
    );

    private static final Set<String> DENIED_TYPE_PREFIXES = Set.of(
            "javax.naming.",
            "javax.sql.",
            "javax.management.",
            "javax.script.",
            "java.lang.Runtime",
            "java.lang.ProcessBuilder",
            "java.lang.ClassLoader",
            "java.lang.Thread",
            "java.lang.reflect.",
            "java.lang.invoke.",
            "java.security.",
            "com.sun.",
            "org.apache.xalan.",
            "org.apache.commons.collections.",
            "org.springframework.jndi.",
            "org.springframework.beans.factory.",
            "org.springframework.context.support.",
            "com.zaxxer.hikari.",
            "com.mchange.",
            "ch.qos.logback.",
            "org.yaml.snakeyaml.",
            "org.codehaus.groovy.",
            "org.mozilla.javascript.",
            "ognl.",
            "bsh."
    );

    private final GenericJackson2JsonRedisSerializer delegate;

    /**
     * 使用默认安全加固的 {@link ObjectMapper} 创建序列化器。
     */
    public SafeJacksonRedisSerializer() {
        this(null, Set.of());
    }

    /**
     * 基于给定的基础 {@link ObjectMapper} 复制并加固创建序列化器（不污染传入实例）。
     *
     * @param baseMapper 基础映射器，可为 {@code null}
     */
    public SafeJacksonRedisSerializer(ObjectMapper baseMapper) {
        this(baseMapper, Set.of());
    }

    /**
     * 使用默认映射器并追加业务类型包白名单创建序列化器。
     *
     * @param allowedPackages 额外允许反序列化的包前缀或全限定类名
     */
    public SafeJacksonRedisSerializer(Collection<String> allowedPackages) {
        this(null, allowedPackages);
    }

    /**
     * 基于给定的基础 {@link ObjectMapper} 与额外业务包白名单创建序列化器。
     *
     * @param baseMapper 基础映射器，可为 {@code null}
     * @param allowedPackages 额外允许反序列化的包前缀或全限定类名
     */
    public SafeJacksonRedisSerializer(ObjectMapper baseMapper, Collection<String> allowedPackages) {
        this.delegate = new GenericJackson2JsonRedisSerializer(
                createSafeObjectMapper(baseMapper, normalizeAllowedPrefixes(allowedPackages)));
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
        return createSafeObjectMapper(base, DEFAULT_ALLOWED_PREFIXES);
    }

    static ObjectMapper createSafeObjectMapper(ObjectMapper base, Set<String> allowedPrefixes) {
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
                        return isAllowedClass(clazz, allowedPrefixes);
                    }
                })
                .allowIfBaseType(new BasicPolymorphicTypeValidator.TypeMatcher() {
                    @Override
                    public boolean match(com.fasterxml.jackson.databind.cfg.MapperConfig<?> config, Class<?> clazz) {
                        return isAllowedClass(clazz, allowedPrefixes);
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

    private static Set<String> normalizeAllowedPrefixes(Collection<String> extraPackages) {
        Set<String> prefixes = new LinkedHashSet<>(DEFAULT_ALLOWED_PREFIXES);
        if (extraPackages != null) {
            for (String raw : extraPackages) {
                if (raw == null || raw.isBlank()) {
                    continue;
                }
                String trimmed = raw.trim();
                if ("*".equals(trimmed) || ".".equals(trimmed)) {
                    throw new IllegalArgumentException("Wildcard package '*' is not allowed in Redis serializer allowlist");
                }
                prefixes.add(trimmed);
            }
        }
        return Set.copyOf(prefixes);
    }

    static boolean isAllowedClass(Class<?> clazz, Set<String> allowedPrefixes) {
        if (clazz == null) {
            return false;
        }
        Class<?> target = clazz;
        while (target.isArray()) {
            target = target.getComponentType();
        }
        if (target.isPrimitive()) {
            return true;
        }
        String className = target.getName();
        if (isDeniedClass(className)) {
            return false;
        }
        for (String prefix : allowedPrefixes) {
            if (prefix.endsWith(".")) {
                if (className.startsWith(prefix)) {
                    return true;
                }
            } else if (className.equals(prefix) || className.startsWith(prefix + ".") || className.startsWith(prefix + "$")) {
                return true;
            }
        }
        return false;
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
