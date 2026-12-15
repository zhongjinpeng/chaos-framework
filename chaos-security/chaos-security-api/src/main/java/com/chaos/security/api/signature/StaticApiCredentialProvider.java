package com.chaos.security.api.signature;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 固定凭据列表，通常来自配置 {@code chaos.security.api-signature.clients}。
 *
 * @author Michael
 * @since 1.0.0
 */
public class StaticApiCredentialProvider implements ApiCredentialProvider {

    private final Map<String, ApiCredential> credentials;

    /**
     * 创建固定凭据提供者。
     *
     * @param credentials 凭据列表，AppKey 不能重复
     */
    public StaticApiCredentialProvider(List<ApiCredential> credentials) {
        this.credentials = credentials.stream()
                .collect(Collectors.toUnmodifiableMap(ApiCredential::appKey, Function.identity()));
    }

    @Override
    public Optional<ApiCredential> find(String appKey) {
        return Optional.ofNullable(credentials.get(appKey));
    }
}
