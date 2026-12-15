package com.chaos.trace.log;

import com.chaos.core.context.ContextMdcKeys;

/**
 * 框架统一 MDC 字段名。
 *
 * <p>{@link #TRACE_ID} 与 {@link #SPAN_ID} 刻意与 Micrometer Tracing 使用同名字段，保证日志模板只需一套配置。
 * 为避免两套 ID 互相覆盖，Web 层在检测到 Micrometer Tracer 时会直接沿用其当前 span 的 ID
 * （见 chaos-web 的 {@code CurrentSpanProvider}），而不是自行生成。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class MdcKeys {

    /**
     * 链路追踪 ID。
     */
    public static final String TRACE_ID = ContextMdcKeys.TRACE_ID;

    /**
     * 当前调用跨度 ID。
     */
    public static final String SPAN_ID = ContextMdcKeys.SPAN_ID;

    /**
     * 用户 ID。
     */
    public static final String USER_ID = ContextMdcKeys.USER_ID;

    /**
     * 租户 ID。
     */
    public static final String TENANT_ID = ContextMdcKeys.TENANT_ID;

    /**
     * 灰度流量标签。
     */
    public static final String GRAY_TAG = ContextMdcKeys.GRAY_TAG;

    /**
     * 应用名称。
     */
    public static final String APP_NAME = ContextMdcKeys.APP_NAME;

    /**
     * 请求 URI。
     */
    public static final String URI = ContextMdcKeys.URI;

    /**
     * 客户端 IP。
     */
    public static final String IP = ContextMdcKeys.IP;

    /**
     * 请求耗时，单位毫秒。
     */
    public static final String COST = ContextMdcKeys.COST;

    private MdcKeys() {
    }
}
