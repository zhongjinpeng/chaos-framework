package com.chaos.authorization.mfa;

import com.nimbusds.jose.util.JSONObjectUtils;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;

/**
 * 需要第二步验证时在标准 OAuth2 错误响应中附带 {@code mfa_token}、{@code mfa_methods}、{@code expires_in}，
 * 其余错误交给原处理器。
 *
 * @author Michael
 * @since 4.4.0
 */
public class MfaTokenErrorResponseHandler implements AuthenticationFailureHandler {

    private final AuthenticationFailureHandler delegate;

    public MfaTokenErrorResponseHandler(AuthenticationFailureHandler delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
    }

    @Override
    public void onAuthenticationFailure(HttpServletRequest request, HttpServletResponse response,
                                        AuthenticationException exception) throws IOException, ServletException {
        if (!(exception instanceof MfaRequiredException required)) {
            delegate.onAuthenticationFailure(request, response, exception);
            return;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", required.getError().getErrorCode());
        body.put("error_description", required.getError().getDescription());
        body.put("mfa_token", required.challenge().id());
        body.put("mfa_methods", required.methods());
        body.put("expires_in", required.ttl().toSeconds());
        response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
        response.setHeader("Cache-Control", "no-store");
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(JSONObjectUtils.toJSONString(body));
    }
}
