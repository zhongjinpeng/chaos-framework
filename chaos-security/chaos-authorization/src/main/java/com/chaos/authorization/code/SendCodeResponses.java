package com.chaos.authorization.code;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * 发码接口的统一响应：成功 {@code {"sent":true,"expiresIn":秒}}，失败 {@code {"sent":false,"error":...}}。
 *
 * @author Michael
 * @since 4.3.0
 */
public final class SendCodeResponses {

    /** 发码被限流时建议客户端等待的秒数。 */
    private static final String RETRY_AFTER_SECONDS = "60";

    /** 用户 IP 参数的最大长度（IPv6 文本形式加区域标识足够）。 */
    private static final int MAX_USER_IP_LENGTH = 64;

    private SendCodeResponses() {
    }

    /**
     * 发码成功。
     *
     * @param expiresInSeconds 验证码有效秒数
     * @return 200 响应
     */
    public static ResponseEntity<Map<String, Object>> sent(long expiresInSeconds) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sent", true);
        body.put("expiresIn", expiresInSeconds);
        return ResponseEntity.ok(body);
    }

    /**
     * 参数或图形验证码错误。
     *
     * @param error 错误码
     * @return 400 响应
     */
    public static ResponseEntity<Map<String, Object>> badRequest(String error) {
        return ResponseEntity.badRequest().body(failure(error));
    }

    /**
     * 被冷却或配额拒绝。
     *
     * @return 429 响应
     */
    public static ResponseEntity<Map<String, Object>> rateLimited() {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, RETRY_AFTER_SECONDS)
                .body(failure("rate_limited"));
    }

    /**
     * 客户端认证没有通过时的响应：缺少或错误的客户端凭据返回 401 {@code invalid_client}，
     * 客户端没有声明对应授权类型返回 403 {@code unauthorized_client}。
     *
     * @param status 认证状态，不能是 {@link SendCodeClientAuthenticator.Status#AUTHENTICATED}
     * @return 401 / 403 响应
     */
    public static ResponseEntity<Map<String, Object>> clientRejected(SendCodeClientAuthenticator.Status status) {
        if (status == SendCodeClientAuthenticator.Status.UNAUTHORIZED_CLIENT) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(failure("unauthorized_client"));
        }
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .header(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"chaos-authorization\"")
                .body(failure("invalid_client"));
    }

    /**
     * 选取按 IP 配额使用的地址：已认证客户端（通常是业务系统后端代用户调用）可用 {@code user_ip} 参数传入终端用户 IP，
     * 否则使用按可信代理解析的请求 IP。不传 {@code user_ip} 时，同一后端的所有用户共用后端 IP 的配额。
     *
     * @param authenticated 客户端是否已认证
     * @param userIp 请求参数 {@code user_ip}
     * @param requestIp 按可信代理解析的请求 IP
     * @return 用于 IP 配额的地址
     */
    public static String quotaIp(boolean authenticated, String userIp, String requestIp) {
        if (authenticated && userIp != null && !userIp.isBlank() && userIp.trim().length() <= MAX_USER_IP_LENGTH) {
            return userIp.trim();
        }
        return requestIp;
    }

    /**
     * 解析租户参数：{@code tenant_id} 优先，其次 {@code tenant_code}。
     *
     * @param tenantId 租户 ID
     * @param tenantCode 租户编码
     * @return 租户标识，没有时为空字符串
     */
    public static String tenant(String tenantId, String tenantCode) {
        if (tenantId != null && !tenantId.isBlank()) {
            return tenantId.trim();
        }
        return tenantCode == null ? "" : tenantCode.trim();
    }

    private static Map<String, Object> failure(String error) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sent", false);
        body.put("error", error);
        return body;
    }
}
