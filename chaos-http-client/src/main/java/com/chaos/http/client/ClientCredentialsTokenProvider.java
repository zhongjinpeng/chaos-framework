package com.chaos.http.client;

import java.net.URI;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestTemplate;

/**
 * 使用 OAuth2 {@code client_credentials} 获取并本地缓存短期服务令牌；凭据只发往固定授权服务。
 *
 * <p>读取未过期令牌走无锁 {@code volatile} 快照；刷新令牌使用 {@link ReentrantLock} 替代 {@code synchronized}，
 * 避免 JDK 21 虚拟线程在等待授权服务 HTTP 响应期间钉住（Pin）底层平台载体线程。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ClientCredentialsTokenProvider implements ServiceTokenProvider {

    private static final int REFRESH_AHEAD_SECONDS = 30;

    private final URI tokenUri;

    private final String clientId;

    private final String secret;

    private final String scope;

    private final RestTemplate http;

    private final ReentrantLock refreshLock = new ReentrantLock();

    private volatile CachedToken cached = CachedToken.EMPTY;

    /**
     * 创建只向固定授权服务发送凭据的令牌提供方。
     *
     * @param authBase 固定 OAuth2 授权服务地址
     * @param clientId 已注册的服务客户端标识
     * @param secret 环境提供的服务密钥，不得记录日志
     * @param scope 该客户端申请的最小 OAuth2 scope，为空时由授权服务决定
     * @param clients 禁用重定向并设置超时的 HTTP 工厂
     */
    public ClientCredentialsTokenProvider(
            String authBase, String clientId, String secret, String scope, ServiceHttpClients clients) {
        this.tokenUri = ServiceHttpAddress.resolve(authBase, "/oauth2/token");
        if (clientId == null || clientId.isBlank() || secret == null || secret.isBlank()) {
            throw new IllegalArgumentException("服务 OAuth2 凭据必须配置");
        }
        this.clientId = clientId;
        this.secret = secret;
        this.scope = scope;
        this.http = clients.forTimeouts(2500, 5000);
    }

    @Override
    public String token() {
        CachedToken snapshot = this.cached;
        if (snapshot.isValidAt(Instant.now())) {
            return snapshot.value();
        }
        refreshLock.lock();
        try {
            snapshot = this.cached;
            if (snapshot.isValidAt(Instant.now())) {
                return snapshot.value();
            }
            HttpHeaders headers = new HttpHeaders();
            headers.setBasicAuth(clientId, secret);
            headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
            var form = new LinkedMultiValueMap<String, String>();
            form.add("grant_type", "client_credentials");
            if (scope != null && !scope.isBlank()) {
                form.add("scope", scope);
            }
            Map<?, ?> response = http.postForObject(tokenUri, new HttpEntity<>(form, headers), Map.class);
            if (response == null
                    || !(response.get("access_token") instanceof String value)
                    || value.isBlank()
                    || !(response.get("expires_in") instanceof Number duration)
                    || duration.longValue() <= 0) {
                throw new IllegalStateException("授权服务未返回有效服务令牌");
            }
            Instant nextExpiry = Instant.now().plusSeconds(Math.max(1, duration.longValue() - REFRESH_AHEAD_SECONDS));
            this.cached = new CachedToken(value, nextExpiry);
            return value;
        } finally {
            refreshLock.unlock();
        }
    }

    @Override
    public void invalidate() {
        refreshLock.lock();
        try {
            this.cached = CachedToken.EMPTY;
        } finally {
            refreshLock.unlock();
        }
    }

    private record CachedToken(String value, Instant expiresAt) {
        private static final CachedToken EMPTY = new CachedToken(null, Instant.EPOCH);

        boolean isValidAt(Instant now) {
            return value != null && now.isBefore(expiresAt);
        }
    }
}
