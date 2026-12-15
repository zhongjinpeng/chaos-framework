package com.chaos.web.reactive.config;

import com.chaos.security.api.signature.ApiSignatureProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * WebFlux 开放 API 签名配置，与 Servlet 栈共用 {@code chaos.security.api-signature.*}。
 *
 * <p>独立于 {@link ChaosWebReactiveProperties}，因为 {@code chaos-security-api} 是可选依赖；
 * WebFlux 应用没有 Servlet 的 {@code chaos-security}，因此由本类绑定同一前缀。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.security.api-signature")
public class ReactiveApiSignatureProperties extends ApiSignatureProperties {
}
