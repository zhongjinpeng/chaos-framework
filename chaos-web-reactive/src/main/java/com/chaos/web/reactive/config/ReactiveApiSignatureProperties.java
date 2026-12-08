package com.chaos.web.reactive.config;

import com.chaos.security.api.signature.ApiSignatureProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * WebFlux 开放 API 签名配置，字段含义与 Servlet 的 {@code chaos.security.api-signature} 一致。
 *
 * <p>独立于 {@link ChaosWebReactiveProperties}，因为 {@code chaos-security-api} 是可选依赖。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.web.reactive.api-signature")
public class ReactiveApiSignatureProperties extends ApiSignatureProperties {
}
