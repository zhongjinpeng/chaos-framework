package com.chaos.authorization.external;

import com.chaos.authorization.code.VerificationCodeLoginSupport;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.authentication.BadCredentialsException;

/**
 * 企业微信扫码或工作台登录：请求参数 {@code code} 为前端得到的授权码，身份标识为企业内的 {@code userid}。
 *
 * <p>前端必须生成并核对 {@code state}，防止登录被替换为他人账号。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public class WeComIdentityProvider implements ExternalIdentityProvider {

    /** 官方接口地址。 */
    public static final URI DEFAULT_BASE_URL = URI.create("https://qyapi.weixin.qq.com");

    /** 授权码无效、过期或已使用。 */
    private static final Set<String> INVALID_CODE = Set.of("40029", "42003", "40163");

    /** access_token 无效或过期。 */
    private static final Set<String> INVALID_TOKEN = Set.of("40014", "42001");

    private static final Duration EXPIRY_MARGIN = Duration.ofMinutes(5);

    private final String name;
    private final String tenant;
    private final URI baseUrl;
    private final String corpId;
    private final String secret;
    private final HttpIdentityClient client;
    private final Clock clock;
    private String accessToken;
    private Instant accessTokenExpiresAt = Instant.MIN;

    /**
     * @param name           身份源名称
     * @param tenant         所属租户，为空表示不限
     * @param baseUrl        接口地址，{@code null} 使用官方地址
     * @param corpId         企业 ID
     * @param secret         应用 Secret
     * @param connectTimeout 连接超时
     * @param readTimeout    读取超时
     * @param clock          时钟
     */
    public WeComIdentityProvider(String name, String tenant, URI baseUrl, String corpId, String secret,
                                 Duration connectTimeout, Duration readTimeout, Clock clock) {
        this.name = Objects.requireNonNull(name, "name");
        this.tenant = tenant == null ? "" : tenant.trim();
        this.baseUrl = baseUrl == null ? DEFAULT_BASE_URL : baseUrl;
        this.corpId = Objects.requireNonNull(corpId, "corpId");
        this.secret = Objects.requireNonNull(secret, "secret");
        this.client = new HttpIdentityClient(connectTimeout, readTimeout);
        this.clock = Objects.requireNonNull(clock, "clock");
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
        String token = accessToken(null);
        HttpIdentityClient.Response response = userInfo(token, code);
        if (INVALID_TOKEN.contains(response.text("errcode"))) {
            response = userInfo(accessToken(token), code);
        }
        String error = response.text("errcode");
        if (INVALID_CODE.contains(error)) {
            throw new BadCredentialsException("WeCom code rejected: " + error);
        }
        if (!"0".equals(error)) {
            throw new AuthenticationServiceException("WeCom user lookup failed: " + error);
        }
        String userId = response.text("userid");
        if (userId.isEmpty()) {
            // 非企业成员只返回 openid
            throw new BadCredentialsException("WeCom user is not a member of the corporation");
        }
        return new ExternalIdentity(name, userId, userId, null, null, null);
    }

    private HttpIdentityClient.Response userInfo(String token, String code) {
        return client.get(baseUrl.resolve("/cgi-bin/auth/getuserinfo?access_token=" + HttpIdentityClient.encode(token)
                + "&code=" + HttpIdentityClient.encode(code)), Map.of());
    }

    /**
     * 获取应用的 access_token。接口有调用频率限制，必须缓存。
     *
     * @param rejected 刚被拒绝的 token；其它线程已经换新时直接使用新的
     */
    private synchronized String accessToken(String rejected) {
        if (accessToken != null && !accessToken.equals(rejected) && clock.instant().isBefore(accessTokenExpiresAt)) {
            return accessToken;
        }
        HttpIdentityClient.Response response = client.get(baseUrl.resolve("/cgi-bin/gettoken?corpid="
                + HttpIdentityClient.encode(corpId) + "&corpsecret=" + HttpIdentityClient.encode(secret)), Map.of());
        String token = response.text("access_token");
        if (!"0".equals(response.text("errcode")) || token.isEmpty()) {
            throw new AuthenticationServiceException("WeCom token request failed: " + response.text("errcode"));
        }
        long seconds = response.body().get("expires_in") instanceof Number number ? number.longValue() : 0;
        accessToken = token;
        accessTokenExpiresAt = clock.instant().plusSeconds(seconds).minus(EXPIRY_MARGIN);
        return token;
    }
}
