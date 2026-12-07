package com.chaos.security.api.signature;

import com.chaos.core.annotation.Beta;
import java.util.Optional;

/**
 * 按 AppKey 查询调用方凭据。
 *
 * <p>框架提供基于配置的 {@link StaticApiCredentialProvider}；调用方较多或需要在线开通、停用时，
 * 注册自己的实现（如查询数据库并缓存）。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
@FunctionalInterface
public interface ApiCredentialProvider {

    /**
     * 查询凭据。
     *
     * @param appKey 调用方标识
     * @return 凭据；不存在时返回空
     */
    Optional<ApiCredential> find(String appKey);
}
