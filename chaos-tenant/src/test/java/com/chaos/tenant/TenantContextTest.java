package com.chaos.tenant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.chaos.core.context.RequestContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * {@link TenantContext} 测试。
 *
 * @author Michael
 * @since 4.4.0
 */
class TenantContextTest {

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        RequestContext.clear();
    }

    @Test
    void callAsShouldSwitchBothContextsAndRestorePreviousTenant() {
        TenantContext.set(TenantDescriptor.active("t_outer"));

        String inner = TenantContext.callAs("t_inner", () -> TenantContext.tenantId() + "/" + RequestContext.tenantId());

        assertEquals("t_inner/t_inner", inner);
        assertEquals("t_outer", TenantContext.tenantId());
        assertEquals("t_outer", RequestContext.tenantId());
    }

    @Test
    void runAsShouldRestoreRequestTenantWhenActionFails() {
        RequestContext.setTenantId("t_request");

        assertThrows(IllegalStateException.class, () -> TenantContext.runAs("t_inner", () -> {
            throw new IllegalStateException("boom");
        }));

        assertTrue(TenantContext.current().isEmpty());
        assertEquals("t_request", TenantContext.tenantId());
    }

    @Test
    void callAsShouldRejectBlankTenant() {
        assertThrows(IllegalArgumentException.class, () -> TenantContext.callAs(" ", () -> null));
    }
}
