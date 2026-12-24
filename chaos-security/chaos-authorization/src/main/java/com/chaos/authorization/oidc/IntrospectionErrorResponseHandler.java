package com.chaos.authorization.oidc;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.MediaType;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.web.authentication.OAuth2ErrorAuthenticationFailureHandler;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;

/**
 * 内省端点的错误响应：客户端缺少内省作用域时返回 403，其余错误沿用 Spring Authorization Server 的默认响应。
 *
 * @author Michael
 * @since 4.4.0
 */
public class IntrospectionErrorResponseHandler implements AuthenticationFailureHandler {

    private final AuthenticationFailureHandler delegate = new OAuth2ErrorAuthenticationFailureHandler();

    @Override
    public void onAuthenticationFailure(
            HttpServletRequest request,
            HttpServletResponse response,
            AuthenticationException exception) throws IOException, ServletException {
        if (exception instanceof OAuth2AuthenticationException oauth2
                && OAuth2ErrorCodes.INSUFFICIENT_SCOPE.equals(oauth2.getError().getErrorCode())) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getWriter().write("{\"error\":\"insufficient_scope\","
                    + "\"error_description\":\"client is not allowed to introspect tokens\"}");
            return;
        }
        delegate.onAuthenticationFailure(request, response, exception);
    }
}
