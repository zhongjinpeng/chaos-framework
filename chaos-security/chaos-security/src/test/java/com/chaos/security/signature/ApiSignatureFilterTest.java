package com.chaos.security.signature;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.audit.AuditAction;
import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.security.api.auth.LoginUser;
import com.chaos.security.api.signature.ApiCredential;
import com.chaos.security.api.signature.ApiSignatureErrorCode;
import com.chaos.security.api.signature.ApiSignatureVerifier;
import com.chaos.security.api.signature.ApiSignatures;
import com.chaos.security.api.signature.InMemoryNonceStore;
import com.chaos.security.api.signature.StaticApiCredentialProvider;
import com.chaos.test.audit.CapturingAuditEventPublisher;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * {@link ApiSignatureFilter} 单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class ApiSignatureFilterTest {

    private static final String SECRET = "partner-secret";

    private final CapturingAuditEventPublisher auditPublisher = new CapturingAuditEventPublisher();

    private final List<String> recordedMetrics = new ArrayList<>();

    private final ApiSignatureFilter filter = new ApiSignatureFilter(
            new ApiSignatureVerifier(
                    new StaticApiCredentialProvider(List.of(
                            new ApiCredential("partner-a", SECRET, "tenant-a", Set.of("order:read"), true))),
                    new InMemoryNonceStore(), Duration.ofMinutes(5), Clock.systemUTC()),
            List.of("/open/**"),
            1024,
            auditPublisher,
            (name, tags) -> recordedMetrics.add(name + ":" + String.join(",", tags)));

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    void shouldAuthenticateSignedRequestAndKeepBodyReadable() throws Exception {
        String body = "{\"orderNo\":\"A1\"}";
        MockHttpServletRequest request = signedRequest("/open/orders/detail", body, "nonce-0001");
        AtomicReference<String> downstreamBody = new AtomicReference<>();
        AtomicReference<Object> principal = new AtomicReference<>();
        MockFilterChain chain = new MockFilterChain(new jakarta.servlet.http.HttpServlet() {
            @Override
            protected void service(HttpServletRequest req, jakarta.servlet.http.HttpServletResponse res)
                    throws java.io.IOException {
                downstreamBody.set(new String(req.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
                principal.set(SecurityContextHolder.getContext().getAuthentication().getPrincipal());
            }
        });

        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(downstreamBody.get()).isEqualTo(body);
        assertThat(principal.get()).isInstanceOfSatisfying(LoginUser.class, user -> {
            assertThat(user.userId()).isEqualTo("app:partner-a");
            assertThat(user.tenantId()).isEqualTo("tenant-a");
            assertThat(user.permissions()).containsExactly("order:read");
        });
    }

    @Test
    void shouldRejectTamperedBodyWith401() throws Exception {
        MockHttpServletRequest request = signedRequest("/open/orders/detail", "{\"a\":1}", "nonce-0002");
        request.setContent("{\"a\":2}".getBytes(StandardCharsets.UTF_8));
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString(StandardCharsets.UTF_8))
                .contains("API_SIGNATURE_INVALID_UNAUTHORIZED")
                .contains(ApiSignatureErrorCode.API_SIGNATURE_INVALID_UNAUTHORIZED.message());
        assertThat(chain.getRequest()).isNull();
        assertThat(recordedMetrics).containsExactly(
                ChaosMeterNames.SECURITY_AUTH_FAILED + ":source,resource-server,reason,invalid-signature");
        assertThat(auditPublisher.events()).singleElement().satisfies(event -> {
            assertThat(event.action()).isEqualTo(AuditAction.AUTH_LOGIN_FAILURE);
            assertThat(event.principalId()).isEqualTo("app:partner-a");
            assertThat(event.uri()).isEqualTo("/open/orders/detail");
        });
    }

    @Test
    void shouldIgnorePathsOutsideConfiguredPatterns() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/orders/create");
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, new MockHttpServletResponse(), chain);

        assertThat(chain.getRequest()).isSameAs(request);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void shouldResolveLocalizedMessageFromMessageSourceAndFallbackToEnglishDefault() throws Exception {
        StaticMessageSource messageSource = new StaticMessageSource();
        messageSource.addMessage(
                ApiSignatureErrorCode.API_SIGNATURE_MISSING_UNAUTHORIZED.messageKey(),
                Locale.SIMPLIFIED_CHINESE,
                "缺少开放 API 签名请求头");
        ApiSignatureFilter i18nFilter = new ApiSignatureFilter(
                new ApiSignatureVerifier(
                        new StaticApiCredentialProvider(List.of()),
                        new InMemoryNonceStore(),
                        Duration.ofMinutes(5),
                        Clock.systemUTC()),
                List.of("/open/**"),
                1024,
                null,
                null,
                messageSource);

        LocaleContextHolder.setLocale(Locale.SIMPLIFIED_CHINESE);
        MockHttpServletResponse zhResponse = new MockHttpServletResponse();
        i18nFilter.doFilter(new MockHttpServletRequest("POST", "/open/orders"), zhResponse, new MockFilterChain());
        assertThat(zhResponse.getContentAsString(StandardCharsets.UTF_8)).contains("缺少开放 API 签名请求头");

        LocaleContextHolder.setLocale(Locale.ENGLISH);
        MockHttpServletResponse enResponse = new MockHttpServletResponse();
        i18nFilter.doFilter(new MockHttpServletRequest("POST", "/open/orders"), enResponse, new MockFilterChain());
        assertThat(enResponse.getContentAsString(StandardCharsets.UTF_8))
                .contains(ApiSignatureErrorCode.API_SIGNATURE_MISSING_UNAUTHORIZED.message());
    }

    @Test
    void shouldExposeSignedFormBodyAsRequestParameters() throws Exception {
        MockHttpServletRequest request = signedRequest("/open/orders/create", "a=1&b=x%20y", "nonce-form-01");
        request.setContentType("application/x-www-form-urlencoded");
        request.addParameter("source", "partner");
        AtomicReference<HttpServletRequest> downstream = new AtomicReference<>();
        MockFilterChain chain = new MockFilterChain(new jakarta.servlet.http.HttpServlet() {
            @Override
            protected void service(HttpServletRequest req, jakarta.servlet.http.HttpServletResponse res) {
                downstream.set(req);
            }
        });

        filter.doFilter(request, new MockHttpServletResponse(), chain);

        assertThat(downstream.get().getParameter("a")).isEqualTo("1");
        assertThat(downstream.get().getParameter("b")).isEqualTo("x y");
        assertThat(downstream.get().getParameter("source")).isEqualTo("partner");
    }

    @Test
    void shouldVerifySignedFormPutWhenBodyIsCachedBeforeFormContentFilter() throws Exception {
        MockHttpServletRequest request = signedRequest("PUT", "/open/orders/update", "a=1", "nonce-form-02");
        request.setContentType("application/x-www-form-urlencoded");
        AtomicReference<String> param = new AtomicReference<>();
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain(new jakarta.servlet.http.HttpServlet() {
            @Override
            protected void service(HttpServletRequest req, jakarta.servlet.http.HttpServletResponse res) {
                param.set(req.getParameter("a"));
            }
        }, new ApiSignatureBodyCachingFilter(List.of("/open/**"), 1024),
                new org.springframework.web.filter.FormContentFilter(), filter);

        chain.doFilter(request, response);

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(param.get()).isEqualTo("1");
    }

    @Test
    void shouldReturn503WhenCredentialStoreFails() throws Exception {
        ApiSignatureFilter failing = new ApiSignatureFilter(
                new ApiSignatureVerifier(appKey -> {
                    throw new IllegalStateException("redis down");
                }, new InMemoryNonceStore(), Duration.ofMinutes(5), Clock.systemUTC()),
                List.of("/open/**"), 1024);
        MockHttpServletResponse response = new MockHttpServletResponse();

        failing.doFilter(signedRequest("/open/orders/detail", "{}", "nonce-0503"), response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(503);
    }

    /**
     * 畸形查询串是请求无效（401），不能被当成校验服务不可用（503）。
     */
    @Test
    void shouldRejectMalformedQueryWith401InsteadOf503() throws Exception {
        MockHttpServletRequest request = signedRequest("/open/orders/detail", "{}", "nonce-0401");
        request.setQueryString("a=%zz");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString(StandardCharsets.UTF_8)).contains("API_SIGNATURE_INVALID_UNAUTHORIZED");
        assertThat(chain.getRequest()).isNull();
    }

    private static MockHttpServletRequest signedRequest(String path, String body, String nonce) {
        return signedRequest("POST", path, body, nonce);
    }

    private static MockHttpServletRequest signedRequest(String method, String path, String body, String nonce) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.setQueryString("source=partner");
        request.setContent(body.getBytes(StandardCharsets.UTF_8));
        String timestamp = String.valueOf(System.currentTimeMillis());
        String canonical = ApiSignatures.canonicalString(method, path, "source=partner", "partner-a", timestamp, nonce,
                ApiSignatures.sha256Hex(body.getBytes(StandardCharsets.UTF_8)));
        request.addHeader(ChaosHeaders.APP_KEY, "partner-a");
        request.addHeader(ChaosHeaders.TIMESTAMP, timestamp);
        request.addHeader(ChaosHeaders.NONCE, nonce);
        request.addHeader(ChaosHeaders.SIGNATURE, ApiSignatures.sign(SECRET, canonical));
        return request;
    }

    @Test
    void cachedBodyShouldMergeFormBodyParametersOnlyForPost() {
        byte[] body = "amount=100".getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest put = new MockHttpServletRequest("PUT", "/open/orders");
        put.setContentType("application/x-www-form-urlencoded");
        put.setQueryString("v=1");
        put.addParameter("v", "1");
        // PUT 表单由外层 FormContentFilter 解析，本包装只返回查询串参数，避免重复
        CachedBodyHttpServletRequest cachedPut = new CachedBodyHttpServletRequest(put, body);
        assertThat(cachedPut.getParameterValues("amount")).isNull();
        assertThat(cachedPut.getParameter("v")).isEqualTo("1");

        MockHttpServletRequest post = new MockHttpServletRequest("POST", "/open/orders");
        post.setContentType("application/x-www-form-urlencoded");
        post.setQueryString("v=1");
        post.addParameter("v", "1");
        CachedBodyHttpServletRequest cachedPost = new CachedBodyHttpServletRequest(post, body);
        assertThat(cachedPost.getParameterValues("amount")).containsExactly("100");
        assertThat(cachedPost.getParameterValues("v")).containsExactly("1");
    }
}
