package com.chaos.autoconfigure.mybatis;

import com.chaos.core.id.SnowflakeNodeAllocator;
import com.chaos.mybatis.config.ChaosMybatisProperties;
import com.chaos.redis.id.RedissonSnowflakeNodeAllocator;
import com.chaos.redis.key.RedisKeyPrefix;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.core.env.Environment;
import org.springframework.util.ClassUtils;

/**
 * 按需创建 Redis 雪花节点分配器的装配辅助类。
 *
 * <p>chaos-redis 与 Redisson 在 chaos-autoconfigure 中都是可选依赖，{@code @Bean} 方法签名不能引用它们；
 * 只有 {@link #isPresent(ClassLoader)} 为真时才会调用 {@link #create}，从而在缺少这些 jar 时不会加载本类引用的类型。</p>
 *
 * <p>跨服务共享命名空间保护：当显式配置 {@code chaos.mybatis.id-generator.namespace} 时，不叠加单服务级
 * {@code chaos.redis.key-prefix}，确保写同一组数据库表的多个服务在同一份 Redis 槽位空间内互斥分配节点。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
final class RedisSnowflakeNodeAllocators {

    private RedisSnowflakeNodeAllocators() {
    }

    /**
     * 判断 Redisson 与 chaos-redis 的分配器实现是否都在类路径上。
     */
    static boolean isPresent(ClassLoader classLoader) {
        return ClassUtils.isPresent("org.redisson.api.RedissonClient", classLoader)
                && ClassUtils.isPresent("com.chaos.redis.id.RedissonSnowflakeNodeAllocator", classLoader);
    }

    /**
     * 存在 RedissonClient Bean 时创建分配器，并登记 Bean 销毁依赖顺序确保先释放租约再关闭 Redisson。
     *
     * @param beanFactory Bean 工厂
     * @param properties ID 生成器配置
     * @param environment 环境，用于读取默认命名空间 {@code spring.application.name}
     * @return 分配器；没有 RedissonClient 时返回 {@code null}
     */
    static SnowflakeNodeAllocator create(
            BeanFactory beanFactory,
            ChaosMybatisProperties.IdGenerator properties,
            Environment environment) {
        RedissonClient redissonClient = beanFactory.getBeanProvider(RedissonClient.class).getIfAvailable();
        if (redissonClient == null) {
            return null;
        }
        if (beanFactory instanceof ConfigurableBeanFactory configurable) {
            String[] redissonNames = beanFactory instanceof org.springframework.beans.factory.ListableBeanFactory lbf
                    ? lbf.getBeanNamesForType(RedissonClient.class, false, false)
                    : new String[0];
            for (String redissonBeanName : redissonNames) {
                configurable.registerDependentBean(redissonBeanName, "identifierGenerator");
            }
        }
        String configuredNamespace = properties.getNamespace();
        boolean sharedCrossServiceNamespace = configuredNamespace != null && !configuredNamespace.isBlank();
        String namespace = sharedCrossServiceNamespace
                ? configuredNamespace.trim()
                : environment.getProperty("spring.application.name", "application");
        RedisKeyPrefix effectivePrefix = sharedCrossServiceNamespace
                ? RedisKeyPrefix.none()
                : beanFactory.getBeanProvider(RedisKeyPrefix.class).getIfAvailable(RedisKeyPrefix::none);
        return new RedissonSnowflakeNodeAllocator(redissonClient, effectivePrefix, namespace, properties.getLeaseTime());
    }
}
