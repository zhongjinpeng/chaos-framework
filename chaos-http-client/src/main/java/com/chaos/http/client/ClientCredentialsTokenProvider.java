package com.chaos.http.client;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;

/**
 * 使用 OAuth2 {@code client_credentials} 获取并本地缓存短期服务令牌；凭据只发往固定授权服务。
 *
 * <p>读取未过期令牌走无锁 {@code volatile} 快照；刷新令牌使用 {@link ReentrantLock} 替代 {@code synchronized}，
 * 避免 JDK 21 虚拟线程在等待授权服务 HTTP 响应期间钉住（Pin）底层平台载体线程。同一时刻只有一个线程刷新
 * （single-flight），其余线程等待其结果。</p>
 *
 * <p>刷新失败会被短暂缓存（负缓存）：退避窗口内的调用直接快速失败、不再访问授权服务，也不排队等待刷新锁；
 * 退避时长从 {@value #INITIAL_BACKOFF_MILLIS} 毫秒起按失败次数指数增长，上限 {@value #MAX_BACKOFF_MILLIS} 毫秒，
 * 任一次刷新成功即清零。这样授权服务故障期间调用方不会因串行等待 HTTP 超时而堆积线程。</p>
 *
 * <p>等待刷新锁的线程最多等待 {@value #REFRESH_WAIT_MILLIS} 毫秒（略大于一次令牌请求的连接 + 读取超时），
 * 超时即快速失败，不会无限排队。下游返回 401 时应调用 {@link #invalidate(String)} 传入请求实际携带的令牌：
 * 只有缓存仍是该旧令牌时才清空，并发的多个 401 不会把其他线程刚刷新的新令牌反复清掉、引发串行刷新风暴。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ClientCredentialsTokenProvider implements ServiceTokenProvider {

    private static final int REFRESH_AHEAD_SECONDS = 30;

    static final long INITIAL_BACKOFF_MILLIS = 1_000L;

    static final long MAX_BACKOFF_MILLIS = 30_000L;

    static final long REFRESH_WAIT_MILLIS = 8_000L;

    private static final int CONNECT_TIMEOUT_MILLIS = 2500;

    private static final int READ_TIMEOUT_MILLIS = 5000;

    private final URI tokenUri;

    private final String clientId;

    private final String secret;

    private final String scope;

    private final RestClient http;

    private final ReentrantLock refreshLock = new ReentrantLock();

    private final Clock clock;

    private final long refreshWaitMillis;

    private final AtomicReference<CachedToken> cached = new AtomicReference<>(CachedToken.EMPTY);

    private volatile RefreshFailure failure;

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
        this(authBase, clientId, secret, scope, clients, Clock.systemUTC());
    }

    ClientCredentialsTokenProvider(
            String authBase, String clientId, String secret, String scope, ServiceHttpClients clients, Clock clock) {
        this(authBase, clientId, secret, scope, clients, clock, REFRESH_WAIT_MILLIS);
    }

    ClientCredentialsTokenProvider(
            String authBase,
            String clientId,
            String secret,
            String scope,
            ServiceHttpClients clients,
            Clock clock,
            long refreshWaitMillis) {
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.refreshWaitMillis = refreshWaitMillis;
        this.tokenUri = ServiceHttpAddress.resolve(authBase, "/oauth2/token");
        if (clientId == null || clientId.isBlank() || secret == null || secret.isBlank()) {
            throw new IllegalArgumentException("服务 OAuth2 凭据必须配置");
        }
        this.clientId = clientId;
        this.secret = secret;
        this.scope = scope;
        this.http = clients.forTimeouts(CONNECT_TIMEOUT_MILLIS, READ_TIMEOUT_MILLIS);
    }

    @Override
    public String token() {
        CachedToken snapshot = this.cached.get();
        if (snapshot.isValidAt(clock.instant())) {
            return snapshot.value();
        }
        failFastDuringBackoff();
        acquireRefreshLock();
        try {
            snapshot = this.cached.get();
            if (snapshot.isValidAt(clock.instant())) {
                return snapshot.value();
            }
            failFastDuringBackoff();
            try {
                String value = fetchToken();
                this.failure = null;
                return value;
            } catch (RuntimeException ex) {
                RefreshFailure previous = this.failure;
                int attempts = previous == null ? 1 : previous.attempts() + 1;
                long backoff = Math.min(MAX_BACKOFF_MILLIS, INITIAL_BACKOFF_MILLIS << Math.min(attempts - 1, 16));
                this.failure = new RefreshFailure(ex, clock.instant().plusMillis(backoff), attempts);
                throw ex;
            }
        } finally {
            refreshLock.unlock();
        }
    }

    private void acquireRefreshLock() {
        boolean acquired;
        try {
            acquired = refreshLock.tryLock(refreshWaitMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待服务令牌刷新时线程被中断", ex);
        }
        if (!acquired) {
            throw new IllegalStateException("等待服务令牌刷新超时（" + refreshWaitMillis + " ms）");
        }
    }

    private void failFastDuringBackoff() {
        RefreshFailure current = this.failure;
        if (current != null && clock.instant().isBefore(current.retryAt())) {
            long remaining = Duration.between(clock.instant(), current.retryAt()).toMillis();
            throw new IllegalStateException(
                    "获取服务令牌最近失败，退避中（" + remaining + " ms 后重试）", current.cause());
        }
    }

    private String fetchToken() {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("grant_type", "client_credentials");
        if (scope != null && !scope.isBlank()) {
            form.add("scope", scope);
        }
        Map<?, ?> response = http.post()
                .uri(tokenUri)
                .headers(headers -> headers.setBasicAuth(formEncode(clientId), formEncode(secret)))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(Map.class);
        if (response == null
                || !(response.get("access_token") instanceof String value)
                || value.isBlank()
                || !(response.get("expires_in") instanceof Number duration)
                || duration.longValue() <= 0) {
            throw new IllegalStateException("授权服务未返回有效服务令牌");
        }
        Instant nextExpiry = clock.instant().plusSeconds(Math.max(1, duration.longValue() - REFRESH_AHEAD_SECONDS));
        this.cached.set(new CachedToken(value, nextExpiry));
        return value;
    }

    /** RFC 6749 §2.3.1：client_id 与 client_secret 先做 form-urlencoded 编码再组装 Basic 头，授权服务器会对应解码。 */
    private static String formEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    @Override
    public void invalidate() {
        this.cached.set(CachedToken.EMPTY);
    }

    /**
     * 仅当缓存仍是被下游拒绝的旧令牌时才丢弃；已被其他线程刷新为新令牌时保持不变。
     *
     * @param staleToken 被拒绝请求实际携带的令牌；为 {@code null} 时不做任何处理
     */
    @Override
    public void invalidate(String staleToken) {
        if (staleToken == null) {
            return;
        }
        CachedToken snapshot = this.cached.get();
        if (staleToken.equals(snapshot.value())) {
            this.cached.compareAndSet(snapshot, CachedToken.EMPTY);
        }
    }

    private record RefreshFailure(RuntimeException cause, Instant retryAt, int attempts) {
    }

    private record CachedToken(String value, Instant expiresAt) {
        private static final CachedToken EMPTY = new CachedToken(null, Instant.EPOCH);

        boolean isValidAt(Instant now) {
            return value != null && now.isBefore(expiresAt);
        }
    }
}
