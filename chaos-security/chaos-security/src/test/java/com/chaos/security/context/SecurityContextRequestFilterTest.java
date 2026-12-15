package com.chaos.security.context;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.context.RequestContext;
import com.chaos.core.context.RequestContextAttributes;
import com.chaos.security.api.auth.LoginUser;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.slf4j.MDC;

/**
 * 用户上下文同步过滤器测试。
 */
class SecurityContextRequestFilterTest {

    @AfterEach
    void clear() {
        RequestContext.clear();
        SecurityContextHolder.clearContext();
    }

    /**
     * 请求结束后必须清理写入的用户信息，线程复用时下一个匿名请求不能读到上一个用户。
     */
    @Test
    void shouldNotLeakUserToNextRequestOnSameThread() throws Exception {
        SecurityContextRequestFilter filter = new SecurityContextRequestFilter();
        LoginUser user = new LoginUser("1001", "alice", "tenant-a", Set.of(), Set.of());
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(user, null, java.util.List.of()));
        String[] seen = new String[1];
        String[] seenMdcUser = new String[1];
        String[] seenMdcTenant = new String[1];

        filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(),
                new MockFilterChain() {
                    @Override
                    public void doFilter(jakarta.servlet.ServletRequest request, jakarta.servlet.ServletResponse response) {
                        seen[0] = RequestContext.userId();
                        seenMdcUser[0] = MDC.get("userId");
                        seenMdcTenant[0] = MDC.get("tenantId");
                        assertThat(request.getAttribute(RequestContextAttributes.USER_ID)).isEqualTo("1001");
                        assertThat(request.getAttribute(RequestContextAttributes.TENANT_ID)).isEqualTo("tenant-a");
                    }
                });

        assertThat(seen[0]).isEqualTo("1001");
        assertThat(seenMdcUser[0]).isEqualTo("1001");
        assertThat(seenMdcTenant[0]).isEqualTo("tenant-a");
        assertThat(RequestContext.userId()).isEmpty();
        assertThat(RequestContext.current()).isEmpty();
        assertThat(MDC.get("userId")).isNull();
        assertThat(MDC.get("tenantId")).isNull();
    }

    /**
     * 当登录用户未绑定租户（如跨租户管理员通过可信网关指定 X-Tenant-Id）时，不得覆盖清空已有的 RequestContext.tenantId()。
     */
    @Test
    void shouldPreserveTrustedProxyTenantWhenUserHasBlankTenantId() throws Exception {
        SecurityContextRequestFilter filter = new SecurityContextRequestFilter();
        RequestContext.set(new com.chaos.core.context.RequestContextSnapshot("trace-1", "", "tenant-from-gateway", "", ""));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(RequestContextAttributes.TENANT_ID, "tenant-from-gateway");

        LoginUser platformAdmin = new LoginUser("admin-1", "root", "", Set.of("admin"), Set.of());
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(platformAdmin, null, java.util.List.of()));

        String[] seenTenant = new String[1];
        String[] seenUser = new String[1];
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {
            seenTenant[0] = RequestContext.tenantId();
            seenUser[0] = RequestContext.userId();
            assertThat(req.getAttribute(RequestContextAttributes.TENANT_ID)).isEqualTo("tenant-from-gateway");
            assertThat(req.getAttribute(RequestContextAttributes.USER_ID)).isEqualTo("admin-1");
        });

        assertThat(seenTenant[0]).isEqualTo("tenant-from-gateway");
        assertThat(seenUser[0]).isEqualTo("admin-1");
        // 请求结束后恢复进入过滤器前的快照（不泄漏 userId）
        assertThat(RequestContext.tenantId()).isEqualTo("tenant-from-gateway");
        assertThat(RequestContext.userId()).isEmpty();
    }
}
