package com.chaos.core.ops;

import com.chaos.core.context.RequestContext;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一次运维操作（Actuator 运维端点上的重放、清理、维护等写操作）的审计记录。
 *
 * @param endpoint 端点 ID，例如 {@code chaosMqOutboxOps}
 * @param action 操作名称，例如 {@code replay}、{@code purge}
 * @param accepted 操作是否被接受并执行；参数被拒绝（例如低于最小保留期）时为 {@code false}
 * @param operator 操作人，取自 {@link RequestContext#userId()}，未知时为 {@code unknown}
 * @param tenantId 调用方租户，未知时为空串
 * @param details 操作参数与结果，按写入顺序保存；值为 {@code null} 的条目被丢弃
 * @author Michael
 * @since 4.4.0
 */
public record OpsAuditEvent(
        String endpoint,
        String action,
        boolean accepted,
        String operator,
        String tenantId,
        Map<String, String> details) {

    /**
     * 未知操作人的占位值。
     */
    public static final String UNKNOWN_OPERATOR = "unknown";

    public OpsAuditEvent {
        if (endpoint == null || endpoint.isBlank()) {
            throw new IllegalArgumentException("endpoint must not be blank");
        }
        if (action == null || action.isBlank()) {
            throw new IllegalArgumentException("action must not be blank");
        }
        operator = operator == null || operator.isBlank() ? UNKNOWN_OPERATOR : operator.trim();
        tenantId = tenantId == null ? "" : tenantId.trim();
        Map<String, String> copy = new LinkedHashMap<>();
        if (details != null) {
            details.forEach((key, value) -> {
                if (key != null && value != null) {
                    copy.put(key, value);
                }
            });
        }
        details = Collections.unmodifiableMap(copy);
    }

    /**
     * 按"键、值、键、值……"的顺序组装操作明细，允许值为 {@code null}（记录时被丢弃）。
     *
     * @param keyValues 交替出现的键与值，个数必须为偶数
     * @return 保持顺序的明细
     */
    public static Map<String, Object> details(Object... keyValues) {
        if (keyValues == null || keyValues.length % 2 != 0) {
            throw new IllegalArgumentException("keyValues must contain an even number of elements");
        }
        Map<String, Object> details = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            details.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return details;
    }

    /**
     * 以当前请求上下文中的用户与租户创建审计记录。
     *
     * @param endpoint 端点 ID
     * @param action 操作名称
     * @param accepted 操作是否被接受并执行
     * @param details 操作参数与结果；值会转成字符串，{@code null} 值被丢弃
     * @return 审计记录
     */
    public static OpsAuditEvent ofCurrentRequest(
            String endpoint, String action, boolean accepted, Map<String, ?> details) {
        Map<String, String> text = new LinkedHashMap<>();
        if (details != null) {
            details.forEach((key, value) -> {
                if (key != null && value != null) {
                    text.put(key, String.valueOf(value));
                }
            });
        }
        return new OpsAuditEvent(endpoint, action, accepted, RequestContext.userId(), RequestContext.tenantId(), text);
    }
}
