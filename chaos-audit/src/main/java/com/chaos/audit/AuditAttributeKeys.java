package com.chaos.audit;

/**
 * 框架写入的审计扩展属性名，查询与展示时按这些键读取。
 *
 * @author Michael
 * @since 1.0.0
 */
public final class AuditAttributeKeys {

    /** 登录名。 */
    public static final String USERNAME = "username";

    /** 登录方式（OAuth2 grant_type）。 */
    public static final String GRANT_TYPE = "grantType";

    /** 设备标识。 */
    public static final String DEVICE_ID = "deviceId";

    /** 客户端 User-Agent。 */
    public static final String USER_AGENT = "userAgent";

    /** 操作日志：业务模块。 */
    public static final String MODULE = "module";

    /** 操作日志：操作描述（由注解模板渲染）。 */
    public static final String DESCRIPTION = "description";

    /** 操作日志：操作对象类型，如 {@code user}。 */
    public static final String TARGET_TYPE = "targetType";

    /** 操作日志：操作对象标识。 */
    public static final String TARGET_ID = "targetId";

    /** 操作日志：耗时（毫秒）。 */
    public static final String DURATION_MS = "durationMs";

    /** 操作日志：失败时的异常类型。 */
    public static final String ERROR_TYPE = "errorType";

    /** 操作日志：数据变更记录（JSON 数组）。 */
    public static final String CHANGES = "changes";

    /** 操作日志：数据变更记录是否因超出单次上限而被截断（取值为 {@code "true"}）。 */
    public static final String CHANGES_TRUNCATED = "changesTruncated";

    private AuditAttributeKeys() {
    }
}
