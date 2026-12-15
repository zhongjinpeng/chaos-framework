package com.chaos.authorization.code;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;
import org.springframework.http.HttpHeaders;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;

/**
 * 发码接口的客户端认证：与令牌端点一样，用 {@code client_secret_basic}（HTTP Basic）或 {@code client_secret_post}
 * （表单参数 {@code client_id} / {@code client_secret}）认证 OAuth2 客户端，并要求客户端声明了对应的验证码授权类型。
 *
 * <p>认证通过后，发码按该客户端的配置执行（是否要求图形验证码、邮件发件人与模板等），并把客户端 ID 传给发送 SPI。
 * 请求不带客户端凭据时视为匿名，由调用方决定是否允许。</p>
 *
 * @author Michael
 * @since 4.3.0
 */
public class SendCodeClientAuthenticator {

    private static final String BASIC_PREFIX = "Basic ";

    private static final String CLIENT_ID = "client_id";

    private static final String CLIENT_SECRET = "client_secret";

    private final RegisteredClientRepository registeredClientRepository;

    private final PasswordEncoder passwordEncoder;

    /**
     * 创建发码客户端认证器。
     *
     * @param registeredClientRepository 客户端仓储
     * @param passwordEncoder 客户端密钥编码器（与令牌端点使用同一个）
     */
    public SendCodeClientAuthenticator(
            RegisteredClientRepository registeredClientRepository, PasswordEncoder passwordEncoder) {
        this.registeredClientRepository =
                Objects.requireNonNull(registeredClientRepository, "registeredClientRepository must not be null");
        this.passwordEncoder = Objects.requireNonNull(passwordEncoder, "passwordEncoder must not be null");
    }

    /**
     * 认证发码请求的客户端。
     *
     * @param request 发码请求
     * @param requiredGrantType 客户端必须声明的授权类型，例如 {@code email_code}
     * @return 认证结果
     */
    public Result authenticate(HttpServletRequest request, AuthorizationGrantType requiredGrantType) {
        Credentials credentials = extract(request);
        if (credentials == null) {
            return Result.anonymous();
        }
        if (credentials.malformed()) {
            return Result.invalidClient();
        }
        RegisteredClient client = registeredClientRepository.findByClientId(credentials.clientId());
        if (client == null
                || !client.getClientAuthenticationMethods().contains(credentials.method())
                || client.getClientSecret() == null
                || isExpired(client.getClientSecretExpiresAt())
                || !passwordEncoder.matches(credentials.clientSecret(), client.getClientSecret())) {
            return Result.invalidClient();
        }
        if (!client.getAuthorizationGrantTypes().contains(requiredGrantType)) {
            return Result.unauthorizedClient(client);
        }
        return Result.authenticated(client);
    }

    private static boolean isExpired(Instant expiresAt) {
        return expiresAt != null && Instant.now().isAfter(expiresAt);
    }

    private static Credentials extract(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header != null && header.regionMatches(true, 0, BASIC_PREFIX, 0, BASIC_PREFIX.length())) {
            return basic(header.substring(BASIC_PREFIX.length()).trim());
        }
        String clientId = request.getParameter(CLIENT_ID);
        String clientSecret = request.getParameter(CLIENT_SECRET);
        if (clientId == null && clientSecret == null) {
            return null;
        }
        if (clientId == null || clientId.isBlank() || clientSecret == null || clientSecret.isBlank()) {
            return Credentials.MALFORMED;
        }
        return new Credentials(clientId, clientSecret, ClientAuthenticationMethod.CLIENT_SECRET_POST, false);
    }

    /**
     * RFC 6749 §2.3.1：client_id 与 client_secret 先做 form-urlencoded 编码，再按 Basic 规则拼接与 Base64 编码。
     */
    private static Credentials basic(String encoded) {
        try {
            String decoded = new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
            int colon = decoded.indexOf(':');
            if (colon <= 0) {
                return Credentials.MALFORMED;
            }
            String clientId = URLDecoder.decode(decoded.substring(0, colon), StandardCharsets.UTF_8);
            String clientSecret = URLDecoder.decode(decoded.substring(colon + 1), StandardCharsets.UTF_8);
            if (clientSecret.isEmpty()) {
                return Credentials.MALFORMED;
            }
            return new Credentials(clientId, clientSecret, ClientAuthenticationMethod.CLIENT_SECRET_BASIC, false);
        } catch (IllegalArgumentException ex) {
            return Credentials.MALFORMED;
        }
    }

    private record Credentials(String clientId, String clientSecret, ClientAuthenticationMethod method,
                               boolean malformed) {

        static final Credentials MALFORMED = new Credentials(null, null, null, true);
    }

    /**
     * 认证结果状态。
     */
    public enum Status {
        /**
         * 请求没有携带客户端凭据。
         */
        ANONYMOUS,
        /**
         * 客户端认证通过且声明了所需授权类型。
         */
        AUTHENTICATED,
        /**
         * 客户端凭据无效（客户端不存在、认证方式未允许、密钥错误或过期）。对应 OAuth2 {@code invalid_client}。
         */
        INVALID_CLIENT,
        /**
         * 客户端认证通过，但没有声明所需授权类型。对应 OAuth2 {@code unauthorized_client}。
         */
        UNAUTHORIZED_CLIENT
    }

    /**
     * 认证结果。
     *
     * @param status 状态
     * @param client 认证通过（或未授权）时的客户端，匿名或凭据无效时为 {@code null}
     */
    public record Result(Status status, RegisteredClient client) {

        static Result anonymous() {
            return new Result(Status.ANONYMOUS, null);
        }

        static Result authenticated(RegisteredClient client) {
            return new Result(Status.AUTHENTICATED, client);
        }

        static Result invalidClient() {
            return new Result(Status.INVALID_CLIENT, null);
        }

        static Result unauthorizedClient(RegisteredClient client) {
            return new Result(Status.UNAUTHORIZED_CLIENT, client);
        }
    }
}
