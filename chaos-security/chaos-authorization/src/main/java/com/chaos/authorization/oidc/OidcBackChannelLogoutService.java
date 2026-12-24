package com.chaos.authorization.oidc;

import com.chaos.authorization.kickout.AuthorizationSession;
import com.chaos.authorization.kickout.AuthorizationSessionOperations;
import com.chaos.authorization.kickout.AuthorizationSessionRegistry;
import com.chaos.authorization.session.AuthorizationSessionAttributes;
import java.net.InetAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;

/**
 * 后端通道登出（OpenID Connect Back-Channel Logout 1.0）：统一登录会话结束时通知在该会话下登录过的应用。
 *
 * <p>按会话索引找到用户在该会话下经授权码流程拿到 {@code id_token} 的授权，对其中登记了
 * {@link ClientOidcSettings#BACKCHANNEL_LOGOUT_URI} 的客户端各发一个签名的 {@code logout_token}
 * （表单 POST，参数名 {@code logout_token}）。通知异步发出，不等待应用响应；应用不可达只记录日志，不重试。</p>
 *
 * <p>触发时机有两个：OIDC 登出端点接受登出请求时由框架自动调用；统一登录会话因其他原因结束
 * （用户在登录页登出、管理员强制下线、会话到期清理）时由业务系统调用 {@link #logoutSession}。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public class OidcBackChannelLogoutService {

    private static final Logger LOGGER = LoggerFactory.getLogger(OidcBackChannelLogoutService.class);

    /**
     * 规范要求的事件标识。
     */
    static final String LOGOUT_EVENT = "http://schemas.openid.net/event/backchannel-logout";

    static final String LOGOUT_TOKEN_TYPE = "logout+jwt";

    private static final String REVOKE_REASON = "backchannel_logout";

    private final OAuth2AuthorizationService authorizationService;

    private final AuthorizationSessionRegistry sessionRegistry;

    private final RegisteredClientRepository registeredClientRepository;

    private final JwtEncoder jwtEncoder;

    private final String issuer;

    private final Duration requestTimeout;

    private final Duration logoutTokenTtl;

    private final Clock clock;

    private final HttpClient httpClient;

    private volatile AuthorizationSessionOperations sessionOperations;

    private volatile boolean revokeAuthorizations;

    /**
     * 创建后端通道登出服务。
     *
     * @param authorizationService 授权存储
     * @param sessionRegistry 会话索引
     * @param registeredClientRepository 客户端仓储
     * @param jwtEncoder 签发 {@code logout_token} 的编码器，与 {@code id_token} 使用同一组签名密钥
     * @param issuer 授权服务器 issuer，授权对象上的 {@code id_token} 没有 {@code iss} 时使用
     * @param requestTimeout 单次通知的连接与响应超时
     * @param logoutTokenTtl {@code logout_token} 的有效期
     */
    public OidcBackChannelLogoutService(
            OAuth2AuthorizationService authorizationService,
            AuthorizationSessionRegistry sessionRegistry,
            RegisteredClientRepository registeredClientRepository,
            JwtEncoder jwtEncoder,
            String issuer,
            Duration requestTimeout,
            Duration logoutTokenTtl) {
        this.authorizationService = Objects.requireNonNull(authorizationService, "authorizationService must not be null");
        this.sessionRegistry = Objects.requireNonNull(sessionRegistry, "sessionRegistry must not be null");
        this.registeredClientRepository =
                Objects.requireNonNull(registeredClientRepository, "registeredClientRepository must not be null");
        this.jwtEncoder = Objects.requireNonNull(jwtEncoder, "jwtEncoder must not be null");
        this.issuer = Objects.requireNonNull(issuer, "issuer must not be null");
        this.requestTimeout = Objects.requireNonNull(requestTimeout, "requestTimeout must not be null");
        this.logoutTokenTtl = Objects.requireNonNull(logoutTokenTtl, "logoutTokenTtl must not be null");
        this.clock = Clock.systemUTC();
        // 不跟随重定向：通知地址是客户端登记的，跟随重定向会把 logout_token 发到没有登记过的地址
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(requestTimeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /**
     * 设置通知后是否撤销这些应用在该会话下拿到的令牌。
     *
     * @param sessionOperations 会话操作，可为 {@code null}（不撤销）
     * @param revokeAuthorizations 是否撤销
     */
    public void setRevokeAuthorizations(AuthorizationSessionOperations sessionOperations, boolean revokeAuthorizations) {
        this.sessionOperations = sessionOperations;
        this.revokeAuthorizations = revokeAuthorizations && sessionOperations != null;
    }

    /**
     * 通知在指定统一登录会话下登录过的应用：该会话已结束。
     *
     * @param tenantId 用户所属租户，可为空（平台用户，或会话索引不区分租户）
     * @param principalName 用户主体 ID，即 {@code id_token} 的 {@code sub}
     * @param sessionId 统一登录会话标识，即 {@code id_token} 的 {@code sid}；为空时通知该用户登录过的全部应用
     * @return 发出的通知数
     */
    public int logoutSession(String tenantId, String principalName, String sessionId) {
        if (principalName == null || principalName.isBlank()) {
            return 0;
        }
        if (sessionRegistry.isNoop()) {
            LOGGER.warn("Back-channel logout skipped: the authorization session registry is disabled");
            return 0;
        }
        String expectedSessionId = sessionId == null ? "" : sessionId.trim();
        Set<AuthorizationSession> sessions = tenantId == null || tenantId.isBlank()
                ? sessionRegistry.findByPrincipal(principalName)
                : sessionRegistry.findByTenantAndPrincipal(tenantId.trim(), principalName);
        // 同一个应用在同一会话下可能换过多次令牌，按“客户端 + 会话标识”只通知一次
        Map<String, Notification> notifications = new LinkedHashMap<>();
        List<String> authorizationIds = new ArrayList<>();
        for (AuthorizationSession session : sessions) {
            OAuth2Authorization authorization = authorizationService.findById(session.authorizationId());
            if (authorization == null || authorization.getToken(OidcIdToken.class) == null) {
                continue;
            }
            String boundSessionId = AuthorizationSessionAttributes.ssoSessionId(authorization).orElse("");
            if (!expectedSessionId.isEmpty() && !expectedSessionId.equals(boundSessionId)) {
                continue;
            }
            authorizationIds.add(authorization.getId());
            RegisteredClient client = registeredClientRepository.findById(authorization.getRegisteredClientId());
            URI uri = notificationUri(client);
            if (uri == null) {
                continue;
            }
            notifications.putIfAbsent(client.getId() + '|' + boundSessionId,
                    new Notification(client, uri, principalName, boundSessionId, issuer(authorization)));
        }
        notifications.values().forEach(this::send);
        if (revokeAuthorizations) {
            authorizationIds.forEach(id -> sessionOperations.revokeByAuthorizationId(id, REVOKE_REASON));
        }
        return notifications.size();
    }

    /**
     * 生成 {@code logout_token}。
     *
     * @param clientId 接收通知的客户端 ID，写入 {@code aud}
     * @param subject 用户主体 ID
     * @param sessionId 统一登录会话标识，可为空
     * @param tokenIssuer issuer
     * @return 已签名的 {@code logout_token}
     */
    String logoutToken(String clientId, String subject, String sessionId, String tokenIssuer) {
        Instant now = clock.instant();
        JwtClaimsSet.Builder claims = JwtClaimsSet.builder()
                .issuer(tokenIssuer)
                .subject(subject)
                .audience(List.of(clientId))
                .issuedAt(now)
                .expiresAt(now.plus(logoutTokenTtl))
                .id(UUID.randomUUID().toString())
                .claim("events", Map.of(LOGOUT_EVENT, Map.of()));
        if (sessionId != null && !sessionId.isBlank()) {
            claims.claim("sid", sessionId);
        }
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).type(LOGOUT_TOKEN_TYPE).build();
        return jwtEncoder.encode(JwtEncoderParameters.from(header, claims.build())).getTokenValue();
    }

    /**
     * 校验客户端登记的通知地址：必须是 https，本机回环地址可以用 http；不允许带用户信息与片段。
     *
     * @param client 客户端
     * @return 通知地址；未登记或不合法时返回 {@code null}
     */
    static URI notificationUri(RegisteredClient client) {
        String configured = ClientOidcSettings.backchannelLogoutUri(client);
        if (configured.isEmpty()) {
            return null;
        }
        try {
            URI uri = URI.create(configured);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(java.util.Locale.ROOT);
            String host = uri.getHost();
            if (host == null || uri.getUserInfo() != null || uri.getFragment() != null) {
                throw new IllegalArgumentException("host is required, user info and fragment are not allowed");
            }
            if ("https".equals(scheme) || ("http".equals(scheme) && isLoopback(host))) {
                return uri;
            }
            throw new IllegalArgumentException("https is required");
        } catch (IllegalArgumentException ex) {
            LOGGER.warn("Ignoring the back-channel logout URI of client {}: {}", client.getClientId(), ex.getMessage());
            return null;
        }
    }

    /**
     * 只认 IP 字面量与 localhost，不对其他主机名做解析。
     */
    private static boolean isLoopback(String host) {
        if ("localhost".equalsIgnoreCase(host)) {
            return true;
        }
        String literal = host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
        if (!literal.matches("[0-9A-Fa-f:.]+")) {
            return false;
        }
        try {
            return InetAddress.getByName(literal).isLoopbackAddress();
        } catch (UnknownHostException ex) {
            return false;
        }
    }

    private String issuer(OAuth2Authorization authorization) {
        OAuth2Authorization.Token<OidcIdToken> idToken = authorization.getToken(OidcIdToken.class);
        Object claim = idToken == null || idToken.getClaims() == null ? null : idToken.getClaims().get("iss");
        return claim == null || claim.toString().isBlank() ? issuer : claim.toString();
    }

    private void send(Notification notification) {
        String clientId = notification.client().getClientId();
        try {
            String token = logoutToken(
                    clientId, notification.subject(), notification.sessionId(), notification.issuer());
            HttpRequest request = HttpRequest.newBuilder(notification.uri())
                    .timeout(requestTimeout)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            "logout_token=" + URLEncoder.encode(token, StandardCharsets.UTF_8)))
                    .build();
            CompletableFuture<HttpResponse<Void>> pending =
                    httpClient.sendAsync(request, HttpResponse.BodyHandlers.discarding());
            pending.whenComplete((response, failure) -> {
                if (failure != null) {
                    LOGGER.warn("Back-channel logout notification to client {} failed: {}", clientId, failure.toString());
                } else if (response.statusCode() >= 300) {
                    LOGGER.warn("Back-channel logout notification to client {} was rejected: status={}",
                            clientId, response.statusCode());
                }
            });
        } catch (RuntimeException ex) {
            LOGGER.warn("Back-channel logout notification to client {} could not be sent: {}", clientId, ex.toString());
        }
    }

    private record Notification(RegisteredClient client, URI uri, String subject, String sessionId, String issuer) {
    }
}
