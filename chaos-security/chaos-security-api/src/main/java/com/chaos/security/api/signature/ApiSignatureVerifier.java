package com.chaos.security.api.signature;

import com.chaos.core.annotation.Beta;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 开放 API 签名校验器，Servlet 过滤器与网关过滤器共用。
 *
 * <p>校验顺序：请求头完整 → 时间戳在窗口内 → 凭据存在且启用 → 签名一致 → nonce 未使用。
 * nonce 放在最后记录，避免攻击者用错误签名的请求消耗合法客户端的 nonce。签名比较使用常量时间比较。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public class ApiSignatureVerifier {

    private static final Pattern NONCE_PATTERN = Pattern.compile("[A-Za-z0-9_-]{8,64}");

    private final ApiCredentialProvider credentialProvider;

    private final NonceStore nonceStore;

    private final Duration window;

    private final Clock clock;

    /**
     * 创建校验器。
     *
     * @param credentialProvider 凭据提供者
     * @param nonceStore nonce 存储
     * @param window 允许的时间偏差（前后各算），nonce 保留两倍窗口
     * @param clock 时钟
     */
    public ApiSignatureVerifier(ApiCredentialProvider credentialProvider, NonceStore nonceStore, Duration window,
            Clock clock) {
        this.credentialProvider = Objects.requireNonNull(credentialProvider, "credentialProvider must not be null");
        this.nonceStore = Objects.requireNonNull(nonceStore, "nonceStore must not be null");
        this.window = Objects.requireNonNull(window, "window must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /**
     * 校验请求。
     *
     * @param request 待校验请求
     * @return 校验结果
     */
    public Result verify(SignedRequest request) {
        if (isBlank(request.appKey()) || isBlank(request.timestamp()) || isBlank(request.signature())
                || request.nonce() == null || !NONCE_PATTERN.matcher(request.nonce()).matches()) {
            return Result.failure(ApiSignatureErrorCode.API_SIGNATURE_MISSING_UNAUTHORIZED);
        }
        long timestamp;
        try {
            timestamp = Long.parseLong(request.timestamp());
        } catch (NumberFormatException ex) {
            return Result.failure(ApiSignatureErrorCode.API_SIGNATURE_MISSING_UNAUTHORIZED);
        }
        if (Math.abs(clock.millis() - timestamp) > window.toMillis()) {
            return Result.failure(ApiSignatureErrorCode.API_SIGNATURE_EXPIRED_UNAUTHORIZED);
        }
        Optional<ApiCredential> credential = credentialProvider.find(request.appKey()).filter(ApiCredential::enabled);
        if (credential.isEmpty()) {
            return Result.failure(ApiSignatureErrorCode.API_SIGNATURE_INVALID_UNAUTHORIZED);
        }
        String canonical = ApiSignatures.canonicalString(request.method(), request.path(), request.rawQuery(),
                request.appKey(), request.timestamp(), request.nonce(), request.bodySha256Hex());
        String expected = ApiSignatures.sign(credential.get().secret(), canonical);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                request.signature().getBytes(StandardCharsets.UTF_8))) {
            return Result.failure(ApiSignatureErrorCode.API_SIGNATURE_INVALID_UNAUTHORIZED);
        }
        if (!nonceStore.markIfAbsent(request.appKey(), request.nonce(), window.multipliedBy(2))) {
            return Result.failure(ApiSignatureErrorCode.API_SIGNATURE_REPLAYED_UNAUTHORIZED);
        }
        return new Result(credential.get(), null);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /**
     * 待校验的请求。
     *
     * @param method HTTP 方法
     * @param path 请求路径，不含查询串
     * @param rawQuery 原始查询串，可为 {@code null}
     * @param appKey 请求头 X-App-Key
     * @param timestamp 请求头 X-Timestamp
     * @param nonce 请求头 X-Nonce
     * @param signature 请求头 X-Signature
     * @param bodySha256Hex 服务端计算的请求体 SHA-256
     */
    public record SignedRequest(
            String method,
            String path,
            String rawQuery,
            String appKey,
            String timestamp,
            String nonce,
            String signature,
            String bodySha256Hex) {
    }

    /**
     * 校验结果。
     *
     * @param credential 通过时为调用方凭据
     * @param errorCode 失败时为错误码
     */
    public record Result(ApiCredential credential, ApiSignatureErrorCode errorCode) {

        static Result failure(ApiSignatureErrorCode errorCode) {
            return new Result(null, errorCode);
        }

        /**
         * 是否通过。
         *
         * @return 通过时返回 {@code true}
         */
        public boolean passed() {
            return errorCode == null;
        }
    }
}
