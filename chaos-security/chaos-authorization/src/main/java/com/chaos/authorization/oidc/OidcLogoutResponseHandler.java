package com.chaos.authorization.oidc;

import com.chaos.security.api.auth.ChaosJwtClaims;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.server.authorization.oidc.authentication.OidcLogoutAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.oidc.web.authentication.OidcLogoutAuthenticationSuccessHandler;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;

/**
 * OIDC 登出端点接受登出请求之后的处理：结束统一登录会话、发后端通道登出通知，再按协议重定向。
 *
 * <p>两步都不影响重定向：统一登录会话的结束交给 {@link AuthorizationEndpointPrincipalResolver#onLogout}，
 * 通知其他应用交给 {@link OidcBackChannelLogoutService}，任何一步失败只记录日志。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public class OidcLogoutResponseHandler implements AuthenticationSuccessHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger(OidcLogoutResponseHandler.class);

    private static final String SID = "sid";

    private final AuthenticationSuccessHandler delegate = new OidcLogoutAuthenticationSuccessHandler();

    private final AuthorizationEndpointPrincipalResolver principalResolver;

    private final OidcBackChannelLogoutService backChannelLogoutService;

    /**
     * 创建登出响应处理器。
     *
     * @param principalResolver 统一登录会话接入点，可为 {@code null}
     * @param backChannelLogoutService 后端通道登出服务，可为 {@code null}（未启用）
     */
    public OidcLogoutResponseHandler(
            AuthorizationEndpointPrincipalResolver principalResolver,
            OidcBackChannelLogoutService backChannelLogoutService) {
        this.principalResolver = principalResolver;
        this.backChannelLogoutService = backChannelLogoutService;
    }

    @Override
    public void onAuthenticationSuccess(
            HttpServletRequest request,
            HttpServletResponse response,
            Authentication authentication) throws IOException, ServletException {
        if (authentication instanceof OidcLogoutAuthenticationToken logout) {
            endSession(request, response, logout);
            notifyClients(logout);
        }
        delegate.onAuthenticationSuccess(request, response, authentication);
    }

    private void endSession(HttpServletRequest request, HttpServletResponse response, OidcLogoutAuthenticationToken logout) {
        if (principalResolver == null) {
            return;
        }
        try {
            principalResolver.onLogout(request, response, logout);
        } catch (RuntimeException ex) {
            LOGGER.warn("AuthorizationEndpointPrincipalResolver.onLogout failed: {}", ex.toString());
        }
    }

    /**
     * 只在 {@code id_token} 带 {@code sid} 时通知：没有会话标识就无法确定要通知哪些应用。
     */
    private void notifyClients(OidcLogoutAuthenticationToken logout) {
        OidcIdToken idToken = logout.getIdToken();
        if (backChannelLogoutService == null || idToken == null) {
            return;
        }
        String sessionId = idToken.getClaimAsString(SID);
        if (sessionId == null || sessionId.isBlank()) {
            return;
        }
        try {
            backChannelLogoutService.logoutSession(
                    idToken.getClaimAsString(ChaosJwtClaims.TENANT_ID), idToken.getSubject(), sessionId);
        } catch (RuntimeException ex) {
            LOGGER.warn("Back-channel logout notification failed: {}", ex.toString());
        }
    }
}
