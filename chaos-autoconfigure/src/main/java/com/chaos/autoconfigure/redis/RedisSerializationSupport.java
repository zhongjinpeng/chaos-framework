package com.chaos.autoconfigure.redis;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InvalidClassException;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Set;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.data.redis.serializer.SerializationException;
import org.springframework.data.redis.serializer.StringRedisSerializer;
import org.springframework.util.ClassUtils;

/**
 * 统一 Redis 序列化安全策略支持工具。
 *
 * <p>核心安全治理规则：</p>
 * <ul>
 *     <li>{@link StringRedisTemplate} 保持原生 UTF-8 字符串序列化不变；</li>
 *     <li>业务应用的普通 {@link RedisTemplate} 默认切换为支持 Java {@code record} 与 JSR-310 时间类型的
 *     {@code SafeJacksonRedisSerializer}（带反序列化黑名单防护），彻底淘汰无过滤的 {@code JdkSerializationRedisSerializer}；</li>
 *     <li>OAuth2 授权服务器内部会话存储（含不可变的 Spring Authorization Server 领域对象）使用独立隔离的
 *     {@link ObjectInputFilter} 强白名单二进制序列化器，阻断未知 Gadget 反序列化攻击。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class RedisSerializationSupport {

    /**
     * OAuth2 授权服务器专属 {@link ObjectInputFilter} 严格类型白名单。
     *
     * <p>JDK 部分只放行授权对象图实际用到的包：基础类型与字符串（{@code java.lang}，不含 reflect / invoke 子包）、
     * 集合（{@code java.util} 及并发子包）、时间、数值、URL / URI（issuer claim）与 {@code java.security}（Principal、证书）。
     * 4.4.0 之前是 {@code java.**}，连 {@code java.rmi}、{@code java.lang.reflect}、{@code java.beans}、
     * {@code java.awt} 等反序列化利用链常用的包也一并放行。</p>
     */
    public static final String AUTHORIZATION_FILTER_PATTERN =
            "maxdepth=32;maxarray=100000;maxrefs=50000;"
                    + "java.lang.*;java.util.*;java.util.concurrent.*;java.util.concurrent.atomic.*;java.util.concurrent.locks.*;"
                    + "java.time.**;java.math.*;java.net.URL;java.net.URI;java.net.InetAddress;java.net.Inet4Address;java.net.Inet6Address;"
                    + "java.net.InetSocketAddress;java.security.**;"
                    + "java.sql.Timestamp;java.sql.Date;"
                    + "javax.security.**;org.springframework.security.**;com.nimbusds.**;com.chaos.**;!*";

    private static final boolean SAFE_JACKSON_PRESENT =
            ClassUtils.isPresent("com.chaos.redis.serializer.SafeJacksonRedisSerializer",
                    RedisSerializationSupport.class.getClassLoader())
                    && ClassUtils.isPresent("tools.jackson.databind.ObjectMapper",
                            RedisSerializationSupport.class.getClassLoader());

    private RedisSerializationSupport() {
    }

    /**
     * 创建业务 {@link RedisTemplate} 统一序列化后置处理器。
     *
     * @return {@link BeanPostProcessor} 实例
     */
    public static BeanPostProcessor postProcessor() {
        return postProcessor((Environment) null);
    }

    /**
     * 创建可读取 {@code chaos.redis.serializer.allowed-packages} 白名单配置的业务 {@link RedisTemplate} 后置处理器。
     *
     * @param environment Spring 环境，可为 {@code null}
     * @return {@link BeanPostProcessor} 实例
     */
    public static BeanPostProcessor postProcessor(Environment environment) {
        return new RedisTemplateSerializationPostProcessor(resolveAllowedPackages(environment));
    }

    /**
     * 返回默认的安全业务 Value 序列化器（优先 {@code SafeJacksonRedisSerializer}，缺失 Jackson 时回退至白名单受限 JDK 序列化器）。
     *
     * @return 安全 {@link RedisSerializer}
     */
    public static RedisSerializer<Object> defaultBusinessValueSerializer() {
        return defaultBusinessValueSerializer(Set.of());
    }

    /**
     * 返回带业务包白名单的安全业务 Value 序列化器。
     *
     * @param allowedPackages 业务额外允许反序列化的包前缀或类名
     * @return 安全 {@link RedisSerializer}
     */
    public static RedisSerializer<Object> defaultBusinessValueSerializer(Collection<String> allowedPackages) {
        if (SAFE_JACKSON_PRESENT) {
            return SafeJacksonHolder.create(allowedPackages);
        }
        return authorizationJdkSerializer();
    }

    private static Set<String> resolveAllowedPackages(Environment environment) {
        if (environment == null) {
            return Set.of();
        }
        return Binder.get(environment)
                .bind("chaos.redis.serializer.allowed-packages", Bindable.setOf(String.class))
                .orElseGet(Set::of);
    }

    /**
     * 创建供 OAuth2 授权服务器会话存储使用的白名单受限 JDK 序列化器。
     *
     * @return 带 {@link ObjectInputFilter} 白名单的 {@link RedisSerializer}
     */
    public static RedisSerializer<Object> authorizationJdkSerializer() {
        return new AllowlistJdkRedisSerializer(AUTHORIZATION_FILTER_PATTERN);
    }

    /**
     * 基于现有连接工厂构造专供 OAuth2 授权服务器使用的受限 {@link RedisTemplate}，不污染业务全局 JSON {@code RedisTemplate}。
     *
     * @param connectionFactory Redis 连接工厂
     * @return 独立隔离的授权会话 {@link RedisTemplate}
     */
    public static RedisTemplate<Object, Object> createAuthorizationRedisTemplate(
            RedisConnectionFactory connectionFactory) {
        RedisTemplate<Object, Object> template = new RedisTemplate<>();
        template.setConnectionFactory(connectionFactory);
        StringRedisSerializer keySerializer = new StringRedisSerializer(StandardCharsets.UTF_8);
        RedisSerializer<Object> valueSerializer = authorizationJdkSerializer();
        template.setKeySerializer(keySerializer);
        template.setHashKeySerializer(keySerializer);
        template.setValueSerializer(valueSerializer);
        template.setHashValueSerializer(valueSerializer);
        template.setDefaultSerializer(valueSerializer);
        template.afterPropertiesSet();
        return template;
    }

    private static final class SafeJacksonHolder {
        private SafeJacksonHolder() {
        }

        static RedisSerializer<Object> create(Collection<String> allowedPackages) {
            return new com.chaos.redis.serializer.SafeJacksonRedisSerializer(allowedPackages);
        }
    }

    private static final class RedisTemplateSerializationPostProcessor implements BeanPostProcessor {

        private final Set<String> allowedPackages;

        private RedisTemplateSerializationPostProcessor(Set<String> allowedPackages) {
            this.allowedPackages = allowedPackages == null ? Set.of() : Set.copyOf(allowedPackages);
        }

        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) {
            if (!(bean instanceof RedisTemplate<?, ?> template)
                    || bean instanceof StringRedisTemplate) {
                return bean;
            }
            StringRedisSerializer keySerializer = new StringRedisSerializer(StandardCharsets.UTF_8);
            template.setKeySerializer(keySerializer);
            template.setHashKeySerializer(keySerializer);

            RedisSerializer<?> valueSerializer = template.getValueSerializer();
            if (valueSerializer == null
                    || "org.springframework.data.redis.serializer.JdkSerializationRedisSerializer"
                            .equals(valueSerializer.getClass().getName())) {
                RedisSerializer<Object> safeSerializer = defaultBusinessValueSerializer(allowedPackages);
                template.setValueSerializer(safeSerializer);
                template.setHashValueSerializer(safeSerializer);
                template.setDefaultSerializer(safeSerializer);
            } else if (template.getHashValueSerializer() == null) {
                template.setHashValueSerializer(valueSerializer);
            }
            return bean;
        }
    }

    static final class AllowlistJdkRedisSerializer implements RedisSerializer<Object> {

        private final ObjectInputFilter filter;

        AllowlistJdkRedisSerializer(String pattern) {
            this.filter = ObjectInputFilter.Config.createFilter(pattern);
        }

        @Override
        public byte[] serialize(Object value) throws SerializationException {
            if (value == null) {
                return new byte[0];
            }
            try (ByteArrayOutputStream bos = new ByteArrayOutputStream(256);
                    ObjectOutputStream oos = new ObjectOutputStream(bos)) {
                oos.writeObject(value);
                oos.flush();
                return bos.toByteArray();
            } catch (IOException ex) {
                throw new SerializationException("Failed to serialize value", ex);
            }
        }

        @Override
        public Object deserialize(byte[] bytes) throws SerializationException {
            if (bytes == null || bytes.length == 0) {
                return null;
            }
            try (ByteArrayInputStream bis = new ByteArrayInputStream(bytes);
                    ObjectInputStream ois = new ObjectInputStream(bis)) {
                ois.setObjectInputFilter(filter);
                return ois.readObject();
            } catch (InvalidClassException ex) {
                throw new SerializationException("Blocked unauthorized class during Redis JDK deserialization", ex);
            } catch (IOException | ClassNotFoundException ex) {
                throw new SerializationException("Failed to deserialize Redis value", ex);
            }
        }
    }
}
