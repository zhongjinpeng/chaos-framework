package com.chaos.web.push;

import com.chaos.core.annotation.Beta;
import com.chaos.core.context.RequestContext;
import com.chaos.core.context.RequestContextAttributes;
import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.push.PushTicket;
import com.chaos.core.push.PushTicketStore;
import com.chaos.trace.log.MdcKeys;
import com.chaos.trace.log.MdcSupport;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;

/**
 * SSE 短期一次性连接票据身份兑换过滤器。
 *
 * <p>位于 Spring Security 过滤器链之后、租户校验与 MVC 控制器之前执行：
 * 当浏览器 {@code EventSource} 通过 {@code GET /api/push/connect?ticket=...} 建立连接且当前请求尚未经 Bearer 令牌认证时，
 * 原子消费一次性票据并将兑换得到的用户与租户写入 {@link RequestContext}、请求属性与 MDC。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public class PushTicketAuthenticationFilter extends OncePerRequestFilter {

    /**
     * 标记当前请求已尝试过票据兑换，避免控制器层重复消费已作废票据。
     */
    static final String TICKET_ATTEMPTED_ATTR = PushTicketAuthenticationFilter.class.getName() + ".ATTEMPTED";

    private static final String CONNECT_PATH = "/api/push/connect";

    private static final UrlPathHelper PATH_HELPER = new UrlPathHelper();

    private final PushTicketStore ticketStore;

    /**
     * 创建票据身份兑换过滤器。
     *
     * @param ticketStore 一次性票据存储
     */
    public PushTicketAuthenticationFilter(PushTicketStore ticketStore) {
        this.ticketStore = Objects.requireNonNull(ticketStore, "ticketStore must not be null");
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!"GET".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String appPath = PATH_HELPER.getPathWithinApplication(request);
        if (!CONNECT_PATH.equals(appPath)) {
            return true;
        }
        String ticket = request.getParameter("ticket");
        return ticket == null || ticket.isBlank();
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        if (!RequestContext.userId().isBlank()) {
            filterChain.doFilter(request, response);
            return;
        }
        request.setAttribute(TICKET_ATTEMPTED_ATTR, Boolean.TRUE);
        Optional<PushTicket> consumed = ticketStore.consume(request.getParameter("ticket").trim());
        if (consumed.isEmpty()) {
            filterChain.doFilter(request, response);
            return;
        }
        PushTicket issued = consumed.get();
        Optional<RequestContextSnapshot> previousContext = RequestContext.current();
        Map<String, String> previousMdc = MdcSupport.copy();
        try {
            RequestContext.setUserId(issued.userId());
            RequestContext.setTenantId(issued.tenantId());
            request.setAttribute(RequestContextAttributes.USER_ID, issued.userId());
            if (!issued.tenantId().isBlank()) {
                request.setAttribute(RequestContextAttributes.TENANT_ID, issued.tenantId());
            }
            MdcSupport.putIfNotBlank(MdcKeys.USER_ID, issued.userId());
            MdcSupport.putIfNotBlank(MdcKeys.TENANT_ID, issued.tenantId());
            filterChain.doFilter(request, response);
        } finally {
            MdcSupport.restore(previousMdc);
            if (previousContext.isPresent()) {
                RequestContext.set(previousContext.get());
            } else {
                RequestContext.clear();
            }
        }
    }
}
