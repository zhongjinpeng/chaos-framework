package com.chaos.authorization.external;

import com.chaos.authorization.code.VerificationCodeLoginSupport;
import java.net.URI;
import java.util.Map;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.authentication.BadCredentialsException;

/**
 * 微信开放平台与飞书网站授权。只用应用范围内的 Open ID 查找预先绑定的账号。
 *
 * @author Michael
 * @since 1.0.0
 */
public final class WebOAuthIdentityProvider implements ExternalIdentityProvider {

    private final String name;
    private final ExternalLoginProperties.Provider config;
    private final HttpIdentityClient client;

    public WebOAuthIdentityProvider(String name, ExternalLoginProperties.Provider config) {
        this(name, config, new HttpIdentityClient(config.getConnectTimeout(), config.getReadTimeout()));
    }

    WebOAuthIdentityProvider(String name, ExternalLoginProperties.Provider config, HttpIdentityClient client) {
        this.name = name;
        this.config = config;
        this.client = client;
        URI callback = config.getRedirectUri();
        if (config.getTenant() == null || config.getTenant().isBlank()
                || config.getClientId() == null || config.getClientId().isBlank()
                || config.getClientSecret() == null || config.getClientSecret().isBlank()
                || callback == null || !"https".equals(callback.getScheme()) || callback.getHost() == null
                || callback.getUserInfo() != null || callback.getFragment() != null || callback.getQuery() != null) {
            throw new IllegalArgumentException("tenant, client-id, client-secret and HTTPS redirect-uri required");
        }
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public String tenant() {
        return config.getTenant();
    }

    @Override
    public ExternalIdentity authenticate(Map<String, Object> parameters) {
        String code = VerificationCodeLoginSupport.code(parameters);
        String subject = switch (config.getType()) {
            case WECHAT -> wechat(code);
            case FEISHU -> feishu(code);
            default -> throw new AuthenticationServiceException("unsupported OAuth provider");
        };
        return new ExternalIdentity(name, subject, null, null, null, null);
    }

    private String wechat(String code) {
        URI uri = URI.create("https://api.weixin.qq.com/sns/oauth2/access_token?appid="
                + HttpIdentityClient.encode(config.getClientId()) + "&secret="
                + HttpIdentityClient.encode(config.getClientSecret()) + "&code="
                + HttpIdentityClient.encode(code) + "&grant_type=authorization_code");
        var result = client.get(uri, Map.of());
        if (result.status() != 200 || result.body().containsKey("errcode")
                || !(result.body().get("openid") instanceof String id) || id.isBlank()
                || result.text("access_token").isBlank()) {
            throw new BadCredentialsException("WeChat authorization rejected");
        }
        return id;
    }

    private String feishu(String code) {
        var token = client.post(URI.create("https://open.feishu.cn/open-apis/authen/v2/oauth/token"),
                Map.of("grant_type", "authorization_code", "client_id", config.getClientId(),
                        "client_secret", config.getClientSecret(), "code", code,
                        "redirect_uri", config.getRedirectUri().toString()));
        if (token.status() != 200 || token.body().containsKey("error")
                || (token.body().containsKey("code") && !"0".equals(token.text("code")))
                || token.text("access_token").isBlank()) {
            throw new BadCredentialsException("Feishu authorization rejected");
        }
        var user = client.get(URI.create("https://open.feishu.cn/open-apis/authen/v1/user_info"),
                Map.of("Authorization", "Bearer " + token.text("access_token")));
        if (user.status() != 200 || !"0".equals(user.text("code"))
                || !(user.body().get("data") instanceof Map<?, ?> data)
                || !(data.get("open_id") instanceof String id) || id.isBlank()) {
            throw new AuthenticationServiceException("Feishu identity unavailable");
        }
        return id;
    }
}
