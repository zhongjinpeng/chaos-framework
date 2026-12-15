package com.chaos.security.api.access;

/**
 * ABAC 属性命名空间。
 *
 * @author Michael
 * @since 1.0.0
 */
public enum AttributeNamespace {
    /**
     * 主体属性。
     */
    SUBJECT,
    /**
     * 资源属性。
     */
    RESOURCE,
    /**
     * 环境属性。
     */
    ENVIRONMENT
}
