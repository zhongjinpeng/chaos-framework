package com.chaos.http.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.context.ContextAccessor;
import com.chaos.core.context.ContextPropagation;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * {@link RequestBearerTokenProvider} 单元测试。
 */
class RequestBearerTokenProviderTest {

    private final RequestBearerTokenProvider provider = new RequestBearerTokenProvider();

    @AfterEach
    void clearRequestContext() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void shouldExtractBearerTokenCaseInsensitively() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(HttpHeaders.AUTHORIZATION, "bearer token-abc");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        assertThat(provider.token()).isEqualTo("token-abc");
    }

    @Test
    void shouldNotForwardNonBearerCredentials() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(HttpHeaders.AUTHORIZATION, "Basic dXNlcjpwYXNz");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        assertThat(provider.token()).isNull();

        MockHttpServletRequest rawRequest = new MockHttpServletRequest();
        rawRequest.addHeader(HttpHeaders.AUTHORIZATION, "raw-token");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(rawRequest));
        assertThat(provider.token()).isNull();
    }

    @Test
    void shouldReturnNullWhenNoRequestOrBlankHeader() {
        assertThat(provider.token()).isNull();

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(HttpHeaders.AUTHORIZATION, "   ");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        assertThat(provider.token()).isNull();

        provider.invalidate();
    }

    @Test
    void shouldPropagateBearerTokenToAsyncThreadsViaContextPropagationAndCleanUp() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer async-jwt-token");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        // 模拟 @Async 任务在 Servlet 请求线程提交时通过 ContextPropagation.wrap 捕获快照
        AtomicReference<String> seenInWorker = new AtomicReference<>();
        AtomicReference<String> seenInNestedWorker = new AtomicReference<>();
        Runnable wrappedTask = ContextPropagation.wrap(() -> {
            seenInWorker.set(provider.token());
            Runnable nested = ContextPropagation.wrap(() -> seenInNestedWorker.set(provider.token()));
            nested.run();
        });

        // 请求线程已结束并清理 RequestContextHolder，工作线程才开始执行
        RequestContextHolder.resetRequestAttributes();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            CompletableFuture.runAsync(wrappedTask, executor).get(5, TimeUnit.SECONDS);
            assertThat(seenInWorker.get()).isEqualTo("async-jwt-token");
            assertThat(seenInNestedWorker.get()).isEqualTo("async-jwt-token");

            // 同一工作线程后续执行无上下文任务时不得残留前一个请求的令牌
            String leaked = CompletableFuture.supplyAsync(provider::token, executor).get(5, TimeUnit.SECONDS);
            assertThat(leaked).isNull();
        } finally {
            executor.shutdownNow();
        }

        try (ContextAccessor.Scope ignored = RequestBearerTokenProvider.withToken("Bearer scoped-token")) {
            assertThat(provider.token()).isEqualTo("scoped-token");
        }
        assertThat(provider.token()).isNull();
    }
}
