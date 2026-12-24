package com.chaos.redis.serializer;

import tools.jackson.databind.DefaultTyping;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.cfg.MapperBuilder;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.jsontype.impl.DefaultTypeResolverBuilder;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator;
import tools.jackson.databind.jsontype.PolymorphicTypeValidator;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import org.springframework.data.redis.serializer.GenericJacksonJsonRedisSerializer;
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

    private final GenericJacksonJsonRedisSerializer delegate;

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
        this.delegate = new GenericJacksonJsonRedisSerializer(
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
        BasicPolymorphicTypeValidator.TypeMatcher allowed = (context, clazz) -> isAllowedClass(clazz, allowedPrefixes);
        PolymorphicTypeValidator ptv = BasicPolymorphicTypeValidator.builder()
                .denyForExactBaseType(ClassLoader.class)
                .denyForExactBaseType(Runnable.class)
                .denyForExactBaseType(Thread.class)
                // 只按“实际子类型”放行。根类型是 Object，若再按基类型放行（allowIfBaseType），
                // Jackson 命中基类型后不再校验 @class，白名单与黑名单会同时失效。
                .allowIfSubType(allowed)
                .build();
        // NON_FINAL_AND_RECORDS：final 的 Java record 与普通业务对象都写入 @class，基础标量与枚举不写。
        DefaultTypeResolverBuilder resolver = new DefaultTypeResolverBuilder(
                ptv, DefaultTyping.NON_FINAL_AND_RECORDS, JsonTypeInfo.As.PROPERTY, JsonTypeInfo.Id.CLASS, "@class");
        MapperBuilder<?, ?> builder = base == null ? JsonMapper.builder() : base.rebuild();
        return builder.findAndAddModules()
                .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)
                .setDefaultTyping(resolver)
                .build();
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
}
