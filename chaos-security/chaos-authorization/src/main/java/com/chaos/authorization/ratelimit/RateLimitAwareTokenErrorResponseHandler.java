package com.chaos.authorization.ratelimit;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.authorization.web.authentication.OAuth2ErrorAuthenticationFailureHandler;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;

/**
 * token 端点错误响应处理器：超出认证配额（错误码 {@link AuthorizationRateLimiter#RATE_LIMITED_ERROR}）时返回
 * HTTP 429 与 {@code Retry-After}，其余错误保持 Spring Authorization Server 默认的 400 OAuth2 错误响应。
 *
 * @author Michael
 * @since 1.0.0
 */
public class RateLimitAwareTokenErrorResponseHandler implements AuthenticationFailureHandler {

    private final AuthenticationFailureHandler delegate;

    private final long retryAfterSeconds;

    /**
     * 创建 token 端点错误响应处理器。
     *
     * @param retryAfterSeconds 429 响应的 {@code Retry-After} 秒数，小于等于 0 时不写该响应头
     */
    public RateLimitAwareTokenErrorResponseHandler(long retryAfterSeconds) {
        this(new OAuth2ErrorAuthenticationFailureHandler(), retryAfterSeconds);
    }

    /**
     * 创建包装指定默认处理器的 token 端点错误响应处理器。
     *
     * @param delegate 默认 OAuth2 错误响应处理器
     * @param retryAfterSeconds 429 响应的 {@code Retry-After} 秒数
     */
    public RateLimitAwareTokenErrorResponseHandler(AuthenticationFailureHandler delegate, long retryAfterSeconds) {
        this.delegate = delegate;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    @Override
    public void onAuthenticationFailure(
            HttpServletRequest request,
            HttpServletResponse response,
            AuthenticationException exception) throws IOException, ServletException {
        if (!isRateLimited(exception)) {
            delegate.onAuthenticationFailure(request, response, exception);
            return;
        }
        if (retryAfterSeconds > 0) {
            response.setHeader("Retry-After", Long.toString(retryAfterSeconds));
        }
        delegate.onAuthenticationFailure(request, new TooManyRequestsResponse(response), exception);
    }

    private static boolean isRateLimited(AuthenticationException exception) {
        return exception instanceof OAuth2AuthenticationException oauth2
                && oauth2.getError() != null
                && AuthorizationRateLimiter.RATE_LIMITED_ERROR.equals(oauth2.getError().getErrorCode());
    }

    /**
     * 把默认处理器写入的 400 状态改写为 429。
     */
    private static final class TooManyRequestsResponse extends HttpServletResponseWrapper {

        private TooManyRequestsResponse(HttpServletResponse response) {
            super(response);
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        }

        @Override
        public void setStatus(int status) {
            super.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        }
    }
}
