package com.chaos.authorization.token;

import com.nimbusds.jose.KeySourceException;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.proc.SecurityContext;
import java.util.List;

/**
 * 能区分"已发布"与"已启用签发"密钥的 JWK 源。
 *
 * <p>两阶段密钥轮换时，新密钥先发布到 JWKS 端点供资源服务验签，延迟到期后才用于签发。实现了本接口的
 * {@code JWKSource} 由授权服务器的 token 签发器按 {@link #getSigningKeys} 选取签名密钥；
 * 未实现时签发器只使用带私钥的密钥。</p>
 *
 * @author Michael
 * @since 2.0.1
 */
public interface SigningKeySource {

    /**
     * 返回当前用于签发的密钥（至多一把带私钥的密钥）。
     *
     * @param selector JWK 选择器
     * @param context 安全上下文，可为 {@code null}
     * @return 匹配的签名密钥
     * @throws KeySourceException 读取密钥失败
     */
    List<JWK> getSigningKeys(JWKSelector selector, SecurityContext context) throws KeySourceException;
}
