package com.chaos.web.idempotent;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.RequestContext;
import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.idempotent.IdempotentAcquisition;
import com.chaos.core.idempotent.IdempotentRecord;
import com.chaos.core.idempotent.IdempotentRecordStore;
import com.chaos.core.idempotent.IdempotentRejectedException;
import com.chaos.core.idempotent.IdempotentRepository;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.trace.TraceContext;
import com.chaos.web.config.ChaosWebProperties;
import com.chaos.web.i18n.ChaosMessageKeys;
import com.chaos.web.i18n.ErrorMessageResolver;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.util.ContentCachingRequestWrapper;

/**
 * Web 请求幂等拦截器。
 *
 * <p>处理流程分三种状态：</p>
 * <ol>
 *     <li><b>已完成</b>：存在首次响应快照，直接回放并结束请求（仅在开启响应回放时）；</li>
 *     <li><b>执行中</b>：占位已被抢占但还没有快照，说明首次请求仍在处理，返回 409 让调用方稍后重试；</li>
 *     <li><b>未开始</b>：占位成功，放行给 Controller。</li>
 * </ol>
 *
 * <p>请求失败时释放占位，允许客户端使用同一个 key 重试；请求成功时保留占位直到 TTL 过期。</p>
 *
 * <p>载荷指纹（{@code chaos.web.idempotent.include-payload-digest=true}）：按 IETF Idempotency-Key 草案语义，
 * 幂等 key 本身不含载荷摘要，摘要作为指纹随占位一起保存在 {@link IdempotentRepository} 中
 * （{@code <key>:fp=<sha256>}）。同一个 key 携带不同载荷再次提交时返回 {@code 422}
 * （{@code COMMON_IDEMPOTENT_PAYLOAD_MISMATCH}），不再作为新请求执行，也不会回放另一份载荷的响应。
 * 占位时通过 {@link IdempotentRepository#acquire(String, Duration, String)} 把指纹写进占位本身并原子比较，
 * 并发重复请求不会因"已占位、指纹标记尚未写入"的窗口被误判为 422；独立的指纹标记用于占位过期后的快照回放校验。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class IdempotentInterceptor implements HandlerInterceptor {

    private static final String IDEMPOTENT_KEY_ATTR = IdempotentInterceptor.class.getName() + ".KEY";

    /**
     * 请求属性：本次占位的持有者令牌，失败释放时用于比较后删除。
     */
    private static final String IDEMPOTENT_OWNER_ATTR = IdempotentInterceptor.class.getName() + ".OWNER";

    /**
     * 请求成功且需要保存响应快照时写入的请求属性，由 {@link IdempotentResponseReplayFilter} 读取。
     */
    static final String REPLAY_CAPTURE_ATTR = IdempotentInterceptor.class.getName() + ".CAPTURE";

    /**
     * 请求属性：本次请求占位成功且开启了回放，响应体需要采集，由 {@link IdempotentResponseReplayFilter} 读取。
     */
    static final String REPLAY_CAPTURE_ENABLED_ATTR = IdempotentInterceptor.class.getName() + ".CAPTURE_ENABLED";

    /**
     * 请求属性：本次请求的载荷指纹标记 key。
     */
    private static final String IDEMPOTENT_FINGERPRINT_ATTR = IdempotentInterceptor.class.getName() + ".FINGERPRINT";

    /**
     * 指纹标记 key 的分隔段：{@code <幂等 key>:fp=<sha256>}。
     */
    static final String FINGERPRINT_SEGMENT = ":fp=";

    /**
     * 指纹标记比占位多保留的时长，保证在占位与响应快照有效期内指纹始终可查。
     */
    private static final Duration FINGERPRINT_TTL_MARGIN = Duration.ofMinutes(1);

    private static final Logger log = LoggerFactory.getLogger(IdempotentInterceptor.class);

    private final IdempotentRepository repository;

    private final IdempotentKeyGenerator keyGenerator;

    private final ChaosWebProperties properties;

    private final IdempotentRecordStore recordStore;

    private final ErrorMessageResolver messageResolver;

    private final ChaosMetrics metrics;

    /**
     * 创建幂等拦截器，不启用响应回放。
     *
     * @param repository 幂等占位仓储
     * @param keyGenerator 幂等 key 生成器
     * @param properties Web 配置
     */
    public IdempotentInterceptor(
            IdempotentRepository repository,
            IdempotentKeyGenerator keyGenerator,
            ChaosWebProperties properties) {
        this(repository, keyGenerator, properties, null, null, null);
    }

    /**
     * 创建幂等拦截器，不上报指标。
     *
     * @param repository 幂等占位仓储
     * @param keyGenerator 幂等 key 生成器
     * @param properties Web 配置
     * @param recordStore 响应快照存储
     * @param messageResolver 文案解析器
     */
    public IdempotentInterceptor(
            IdempotentRepository repository,
            IdempotentKeyGenerator keyGenerator,
            ChaosWebProperties properties,
            IdempotentRecordStore recordStore,
            ErrorMessageResolver messageResolver) {
        this(repository, keyGenerator, properties, recordStore, messageResolver, null);
    }

    /**
     * 创建幂等拦截器。
     *
     * @param repository 幂等占位仓储
     * @param keyGenerator 幂等 key 生成器
     * @param properties Web 配置
     * @param recordStore 响应快照存储；为 {@code null} 时即使配置开启回放也只能退化为返回 409
     * @param messageResolver 文案解析器，可为 {@code null}
     * @param metrics 治理指标上报端口，可为 {@code null}
     */
    public IdempotentInterceptor(
            IdempotentRepository repository,
            IdempotentKeyGenerator keyGenerator,
            ChaosWebProperties properties,
            IdempotentRecordStore recordStore,
            ErrorMessageResolver messageResolver,
            ChaosMetrics metrics) {
        this.repository = repository;
        this.keyGenerator = keyGenerator;
        this.properties = properties;
        this.recordStore = recordStore;
        this.messageResolver = messageResolver != null ? messageResolver : ErrorMessageResolver.none();
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
        warnIfFingerprintNotAtomic(repository, properties);
    }

    /**
     * 开启载荷指纹但仓储没有覆盖带指纹的原子占位方法时提示：占位与指纹标记分两步写入，
     * 并发重复请求落在两步之间会被误判为 422（应为 409）。
     */
    private static void warnIfFingerprintNotAtomic(IdempotentRepository repository, ChaosWebProperties properties) {
        if (repository == null || properties == null || !properties.getIdempotent().isIncludePayloadDigest()) {
            return;
        }
        try {
            Class<?> declaring = repository.getClass()
                    .getMethod("acquire", String.class, java.time.Duration.class, String.class)
                    .getDeclaringClass();
            if (declaring == IdempotentRepository.class) {
                log.warn("幂等仓储 {} 没有覆盖 acquire(key, ttl, fingerprint)，载荷指纹按非原子方式校验："
                        + "并发重复请求可能被误判为 422；请实现原子占位与指纹比较", repository.getClass().getName());
            }
        } catch (NoSuchMethodException ex) {
            // 接口方法一定存在，不会走到这里
        }
    }

    /**
     * 在 Controller 方法执行前校验幂等 key。
     */
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (DispatcherType.ASYNC.equals(request.getDispatcherType())) {
            return true;
        }
        if (!(handler instanceof HandlerMethod handlerMethod)) {
            return true;
        }
        Idempotent annotation = handlerMethod.getMethodAnnotation(Idempotent.class);
        if (annotation == null
                || !properties.getIdempotent().isEnabled()
                || !properties.getIdempotent().appliesTo(request.getMethod())) {
            return true;
        }
        // 与 WebFlux 一致：客户端带了幂等 key 但格式非法时返回 400，而不是当作没带、悄悄失去幂等保护。
        // 只约束内置的 key 生成器；自定义生成器自行决定接受什么格式。
        if (annotation.key().isBlank()
                && keyGenerator instanceof DefaultIdempotentKeyGenerator
                && !DefaultIdempotentKeyGenerator.isAcceptableRequestKey(request.getHeader(headerName()))) {
            metrics.increment(ChaosMeterNames.IDEMPOTENT_REJECTED, ChaosMeterNames.TAG_SOURCE, "web");
            throw new BizException(CommonErrorCode.BAD_REQUEST, messageResolver.resolve(
                    ChaosMessageKeys.MISSING_IDEMPOTENCY_KEY,
                    "Missing or invalid " + headerName() + " header",
                    headerName()));
        }
        String key = resolveKey(annotation, request);
        if (key.isBlank()) {
            if (annotation.requireKey()) {
                throw new BizException(CommonErrorCode.BAD_REQUEST, messageResolver.resolve(
                        ChaosMessageKeys.MISSING_IDEMPOTENCY_KEY,
                        "Missing or invalid " + headerName() + " header",
                        headerName()));
            }
            return true;
        }
        boolean replayEnabled = isReplayEnabled(annotation);
        String fingerprint = properties.getIdempotent().isIncludePayloadDigest()
                ? computeRequestDigest(request, properties.getIdempotent().getMaxPayloadDigestSize())
                : null;
        String fingerprintKey = fingerprint != null ? key + FINGERPRINT_SEGMENT + fingerprint : null;
        // 先查快照再抢占位：占位与快照是两次写入，占位先过期时若只看占位就会重新执行业务，
        // 而快照其实还在。先查快照可以让"已完成"这个状态优先于"未开始"，避免重复执行。
        if (replayEnabled) {
            Optional<IdempotentRecord> record = findRecord(key);
            if (record.isPresent()) {
                rejectIfPayloadMismatch(fingerprintKey);
                replay(response, record.get());
                metrics.increment(ChaosMeterNames.IDEMPOTENT_REPLAYED, ChaosMeterNames.TAG_SOURCE, "web");
                return false;
            }
        }
        Duration ttl = properties.getIdempotent().getTtl();
        String ownerToken = fingerprint == null
                ? repository.acquire(key, ttl).orElse(null)
                : acquireWithFingerprint(key, ttl, fingerprint, fingerprintKey);
        if (ownerToken == null) {
            metrics.increment(ChaosMeterNames.IDEMPOTENT_REJECTED, ChaosMeterNames.TAG_SOURCE, "web");
            throw new IdempotentRejectedException();
        }
        if (fingerprintKey != null) {
            // 占位本身已携带指纹（并发重复请求据此判定）；独立的指纹标记只服务于占位过期后仍有响应快照的回放路径
            try {
                repository.save(fingerprintKey, ttl.plus(FINGERPRINT_TTL_MARGIN));
            } catch (RuntimeException ex) {
                // preHandle 异常退出时 Spring 不会调用本拦截器的 afterCompletion，必须在这里释放占位，
                // 否则同一个幂等键在 TTL 内的重试都会被判为重复请求（409）。
                releaseQuietly(key, ownerToken, ex);
                throw ex;
            }
            request.setAttribute(IDEMPOTENT_FINGERPRINT_ATTR, fingerprintKey);
        }
        request.setAttribute(IDEMPOTENT_KEY_ATTR, key);
        request.setAttribute(IDEMPOTENT_OWNER_ATTR, ownerToken);
        if (replayEnabled) {
            // 只有需要保存快照的请求才让采集过滤器缓存响应体
            request.setAttribute(REPLAY_CAPTURE_ENABLED_ATTR, Boolean.TRUE);
        }
        return true;
    }

    private void releaseQuietly(String key, String ownerToken, RuntimeException cause) {
        try {
            repository.release(key, ownerToken);
        } catch (RuntimeException releaseEx) {
            cause.addSuppressed(releaseEx);
        }
    }

    /**
     * 原子占位并比较指纹：成功返回持有者令牌；重复请求返回 {@code null}；载荷不一致直接抛出 422。
     *
     * <p>仓储未覆盖带指纹占位方法时（{@link IdempotentAcquisition.Outcome#UNVERIFIED}）回退到按指纹标记校验。</p>
     */
    private String acquireWithFingerprint(String key, Duration ttl, String fingerprint, String fingerprintKey) {
        IdempotentAcquisition acquisition = repository.acquire(key, ttl, fingerprint);
        switch (acquisition.outcome()) {
            case ACQUIRED -> {
                return acquisition.ownerToken();
            }
            case PAYLOAD_MISMATCH -> {
                metrics.increment(ChaosMeterNames.IDEMPOTENT_REJECTED, ChaosMeterNames.TAG_SOURCE, "web");
                throw new BizException(CommonErrorCode.IDEMPOTENT_PAYLOAD_MISMATCH);
            }
            case UNVERIFIED -> {
                rejectIfPayloadMismatch(fingerprintKey);
                return null;
            }
            default -> {
                return null;
            }
        }
    }

    /**
     * 同一个 key 已被占用（执行中或已完成）而本次载荷指纹不存在时，说明客户端复用了 key 却改了请求内容，返回 422。
     */
    private void rejectIfPayloadMismatch(String fingerprintKey) {
        if (fingerprintKey != null && !repository.exists(fingerprintKey)) {
            metrics.increment(ChaosMeterNames.IDEMPOTENT_REJECTED, ChaosMeterNames.TAG_SOURCE, "web");
            throw new BizException(CommonErrorCode.IDEMPOTENT_PAYLOAD_MISMATCH);
        }
    }

    /**
     * 请求结束后判断是否需要释放幂等占位，或标记本次响应需要保存为快照。
     */
    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        String key = (String) request.getAttribute(IDEMPOTENT_KEY_ATTR);
        if (key == null) {
            return;
        }
        Object fingerprintKey = request.getAttribute(IDEMPOTENT_FINGERPRINT_ATTR);
        if (isFailed(request, response, ex)) {
            Object ownerToken = request.getAttribute(IDEMPOTENT_OWNER_ATTR);
            repository.release(key, ownerToken == null ? "" : ownerToken.toString());
            if (fingerprintKey != null) {
                repository.remove(fingerprintKey.toString());
            }
            return;
        }
        if (fingerprintKey != null) {
            // 成功后刷新指纹有效期，使其覆盖随后写入的响应快照
            repository.save(fingerprintKey.toString(),
                    properties.getIdempotent().getTtl().plus(FINGERPRINT_TTL_MARGIN));
        }
        if (handler instanceof HandlerMethod handlerMethod) {
            Idempotent annotation = handlerMethod.getMethodAnnotation(Idempotent.class);
            if (annotation != null && isReplayEnabled(annotation)) {
                request.setAttribute(REPLAY_CAPTURE_ATTR, key);
            }
        }
    }

    /**
     * 回放首次响应，还原同名多值响应头，并将当前请求的 {@code X-Trace-Id} 同步到响应头。
     */
    private void replay(HttpServletResponse response, IdempotentRecord record) {
        response.setStatus(record.statusCode());
        if (record.contentType() != null) {
            response.setContentType(record.contentType());
        }
        record.headers().forEach((name, encodedValue) -> {
            if (ChaosHeaders.TRACE_ID.equalsIgnoreCase(name) || encodedValue == null) {
                return;
            }
            String[] parts = encodedValue.split(IdempotentResponseReplayFilter.MULTI_HEADER_DELIMITER, -1);
            response.setHeader(name, parts[0]);
            for (int i = 1; i < parts.length; i++) {
                response.addHeader(name, parts[i]);
            }
        });
        response.setHeader(ChaosHeaders.IDEMPOTENCY_REPLAYED, "true");
        String currentTraceId = TraceContext.traceId();
        if (currentTraceId != null && !currentTraceId.isBlank()) {
            response.setHeader(ChaosHeaders.TRACE_ID, currentTraceId);
        }
        byte[] body = record.body();
        response.setContentLength(body.length);
        try {
            response.getOutputStream().write(body);
        } catch (IOException ioException) {
            throw new UncheckedIOException("Failed to replay idempotent response", ioException);
        }
    }

    private Optional<IdempotentRecord> findRecord(String key) {
        try {
            return recordStore.find(key);
        } catch (RuntimeException ex) {
            log.warn("Failed to read idempotent response record, falling back to normal execution, key={}", key, ex);
            return Optional.empty();
        }
    }

    private boolean isReplayEnabled(Idempotent annotation) {
        return annotation.replay() && properties.getIdempotent().getReplay().isEnabled() && recordStore != null;
    }

    private static boolean isFailed(HttpServletRequest request, HttpServletResponse response, Exception ex) {
        return ex != null
                || request.getAttribute(DispatcherServlet.EXCEPTION_ATTRIBUTE) != null
                || response.getStatus() >= 400;
    }

    /**
     * 解析幂等 key：注解固定值优先，其次为请求头，并按租户、用户、方法和路径隔离；载荷摘要不进入 key，作为指纹单独校验。
     */
    private String headerName() {
        return properties.getIdempotent().getHeaderName();
    }

    private String resolveKey(Idempotent annotation, HttpServletRequest request) {
        String headerKey = request.getHeader(headerName());
        String key = keyGenerator.generate(new IdempotentKeyContext(
                annotation.key(),
                headerKey,
                request.getMethod(),
                request.getRequestURI(),
                TraceContext.traceId(),
                RequestContext.tenantId(),
                RequestContext.userId(),
                ""
        ));
        return key == null ? "" : key;
    }

    /**
     * 查询串、表单参数与请求体直接流式写入 SHA-256，不再拼接中间字节数组：
     * 1MB 请求体原先要额外复制 clone、拼接缓冲扩容与 toByteArray 三份。
     */
    private static String computeRequestDigest(HttpServletRequest request, org.springframework.util.unit.DataSize limit) {
        MessageDigest digest = sha256();
        String query = request.getQueryString();
        if (query != null && !query.isEmpty()) {
            updateUtf8(digest, "q=");
            updateUtf8(digest, query);
            updateUtf8(digest, ";");
        }
        String contentType = request.getContentType();
        boolean isMultipart = contentType != null && contentType.toLowerCase(java.util.Locale.ROOT).startsWith("multipart/");
        if (!isMultipart) {
            Map<String, String[]> params = request.getParameterMap();
            if (params != null && !params.isEmpty()) {
                Map<String, String[]> sorted = new TreeMap<>(params);
                sorted.forEach((k, v) -> {
                    updateUtf8(digest, "p:");
                    updateUtf8(digest, k);
                    updateUtf8(digest, "=");
                    updateUtf8(digest, v == null ? "" : Arrays.toString(v));
                    updateUtf8(digest, ";");
                });
            }
        }
        updateWithBody(request, limit, digest);
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void updateWithBody(HttpServletRequest request, org.springframework.util.unit.DataSize limit,
            MessageDigest digest) {
        BoundedPrefixRequestWrapper bounded =
                org.springframework.web.util.WebUtils.getNativeRequest(request, BoundedPrefixRequestWrapper.class);
        if (bounded != null) {
            // 声明的长度已超限时不读取请求体，直接拒绝
            if (request.getContentLengthLong() > limit.toBytes()) {
                throw payloadTooLarge(limit);
            }
            try {
                if (bounded.isOverflowed()) {
                    // 只对前缀求摘要会把后半段不同的载荷误判为同一请求，超限时明确拒绝
                    throw payloadTooLarge(limit);
                }
                bounded.updateDigest(digest, "b=".getBytes(StandardCharsets.UTF_8));
            } catch (IOException ex) {
                throw new UncheckedIOException("Failed to read request body for idempotent payload digest", ex);
            }
            return;
        }
        ContentCachingRequestWrapper caching =
                org.springframework.web.util.WebUtils.getNativeRequest(request, ContentCachingRequestWrapper.class);
        if (caching != null) {
            byte[] body = caching.getContentAsByteArray();
            if (body.length > 0) {
                updateUtf8(digest, "b=");
                digest.update(body);
            }
        }
    }

    private static ResponseStatusException payloadTooLarge(org.springframework.util.unit.DataSize limit) {
        return new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE,
                "Request body exceeds chaos.web.idempotent.max-payload-digest-size (" + limit + ")");
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm is not available", ex);
        }
    }

    private static void updateUtf8(MessageDigest digest, String text) {
        digest.update(text.getBytes(StandardCharsets.UTF_8));
    }
}
