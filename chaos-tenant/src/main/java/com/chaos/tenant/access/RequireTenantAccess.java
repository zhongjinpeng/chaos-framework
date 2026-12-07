package com.chaos.tenant.access;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares the application-defined tenant access policy required by an HTTP endpoint.
 *
 * <p>Method declarations override type declarations. Policy names are interpreted by the
 * application's {@link TenantAccessAuthorizer}; this annotation does not grant cross-tenant data
 * access by itself.
 *
 * @author Michael
 * @since 1.0.0
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface RequireTenantAccess {

    /**
     * Returns the application-defined policy name.
     *
     * @return policy name understood by the configured authorizer, or blank when {@link #feature()} is used
     */
    String value() default "";

    /**
     * Returns the tenant plan feature or quota key required to invoke this endpoint.
     *
     * <p>When specified, the tenant's active {@code TenantPlan.quotas()} must contain a positive quota
     * for this feature (or the configured {@link TenantAccessAuthorizer} must grant {@code "feature:" + feature}).</p>
     *
     * @return feature/quota code, or blank when not constrained by plan feature
     */
    String feature() default "";
}
