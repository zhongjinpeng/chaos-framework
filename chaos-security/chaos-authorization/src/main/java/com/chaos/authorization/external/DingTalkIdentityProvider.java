package com.chaos.authorization.external;

import com.chaos.authorization.code.VerificationCodeLoginSupport;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.authentication.BadCredentialsException;

/**
 * 钉钉扫码登录：请求参数 {@code code} 为前端得到的 {@code authCode}，身份标识为 {@code unionId}。
 *
 * <p>任何钉钉用户都能完成授权，是否允许登录取决于本系统的账号绑定。前端必须生成并核对 {@code state}。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public class DingTalkIdentityProvider implements ExternalIdentityProvider {

    /** 官方接口地址。 */
    public static final URI DEFAULT_BASE_URL = URI.create("https://api.dingtalk.com");

    private final String name;
    private final String tenant;
    private final URI baseUrl;
    private final String clientId;
    private final String clientSecret;
    private final HttpIdentityClient client;

    /**
     * @param name           身份源名称
     * @param tenant         所属租户，为空表示不限
     * @param baseUrl        接口地址，{@code null} 使用官方地址
     * @param clientId       应用 Client ID（原 AppKey）
     * @param clientSecret   应用 Client Secret（原 AppSecret）
     * @param connectTimeout 连接超时
     * @param readTimeout    读取超时
     */
    public DingTalkIdentityProvider(String name, String tenant, URI baseUrl, String clientId, String clientSecret,
                                    Duration connectTimeout, Duration readTimeout) {
        this.name = Objects.requireNonNull(name, "name");
        this.tenant = tenant == null ? "" : tenant.trim();
        this.baseUrl = baseUrl == null ? DEFAULT_BASE_URL : baseUrl;
        this.clientId = Objects.requireNonNull(clientId, "clientId");
        this.clientSecret = Objects.requireNonNull(clientSecret, "clientSecret");
        this.client = new HttpIdentityClient(connectTimeout, readTimeout);
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public String tenant() {
        return tenant;
    }

    @Override
    public ExternalIdentity authenticate(Map<String, Object> parameters) {
        String code = VerificationCodeLoginSupport.code(parameters);
        HttpIdentityClient.Response token = client.post(baseUrl.resolve("/v1.0/oauth2/userAccessToken"),
                Map.of("clientId", clientId, "clientSecret", clientSecret, "code", code,
                        "grantType", "authorization_code"));
        if (token.status() == 400) {
            throw new BadCredentialsException("DingTalk code rejected: " + token.text("code"));
        }
        String accessToken = token.text("accessToken");
        if (token.status() != 200 || accessToken.isEmpty()) {
            throw new AuthenticationServiceException("DingTalk token request failed: HTTP " + token.status() + " "
                    + token.text("code"));
        }
        HttpIdentityClient.Response user = client.get(baseUrl.resolve("/v1.0/contact/users/me"),
                Map.of("x-acs-dingtalk-access-token", accessToken));
        String unionId = user.text("unionId");
        if (user.status() != 200 || unionId.isEmpty()) {
            throw new AuthenticationServiceException("DingTalk user lookup failed: HTTP " + user.status() + " "
                    + user.text("code"));
        }
        return new ExternalIdentity(name, unionId, null, user.text("nick"), user.text("mobile"), user.text("email"));
    }
}
