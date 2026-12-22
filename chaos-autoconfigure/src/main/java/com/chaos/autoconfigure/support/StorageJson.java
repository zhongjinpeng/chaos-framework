package com.chaos.autoconfigure.support;

import com.chaos.core.constant.ChaosJsonAttributes;
import org.springframework.beans.factory.ObjectProvider;
import tools.jackson.databind.ObjectMapper;

/**
 * 从应用的 {@link ObjectMapper} 派生用于持久化的实例：保留全部模块与配置，只跳过面向 HTTP 响应的值改写。
 *
 * @author Michael
 * @since 4.4.0
 */
public final class StorageJson {

    private StorageJson() {
    }

    /**
     * 使用容器中的映射器派生，容器中没有时使用 Jackson 默认配置。
     *
     * @param provider 应用映射器
     * @return 按原值输出的映射器
     */
    public static ObjectMapper mapper(ObjectProvider<? extends ObjectMapper> provider) {
        ObjectMapper application = provider.getIfAvailable();
        return application == null ? new ObjectMapper() : rawValues(application);
    }

    private static ObjectMapper rawValues(ObjectMapper application) {
        return application.rebuild()
                .defaultAttributes(application.serializationConfig().getAttributes()
                        .withSharedAttribute(ChaosJsonAttributes.RAW_VALUES, Boolean.TRUE))
                .build();
    }
}
