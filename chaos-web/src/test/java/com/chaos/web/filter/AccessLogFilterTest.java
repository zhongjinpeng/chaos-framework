package com.chaos.web.filter;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.chaos.trace.RequestTimingContext;
import jakarta.servlet.AsyncContext;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class AccessLogFilterTest {

    /**
     * 耗时上下文要覆盖整个请求并在结束后清理，线程复用时不能把上一个请求的耗时算进来。
     */
    @Test
    void bindsTimingContextForTheWholeServletRequestAndCleansItAfterward() throws Exception {
        AccessLogFilter filter = new AccessLogFilter("test-service", "test");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/test");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (currentRequest, currentResponse) -> {
            assertThat(RequestTimingContext.current()).isPresent();
            try (RequestTimingContext.StageScope ignored = RequestTimingContext.stage("business")) {
                currentResponse.getWriter().write("ok");
            }
        });

        assertThat(RequestTimingContext.current()).isEmpty();
    }

    /**
     * 健康检查每秒都在调，不能把访问日志刷爆。
     */
    @Test
    void excludesHealthEndpointWhenTimingLogIsEnabled() throws Exception {
        AccessLogFilter filter = new AccessLogFilter("test-service", "test");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/health");

        filter.doFilter(request, new MockHttpServletResponse(), (currentRequest, currentResponse) ->
                assertThat(RequestTimingContext.current()).isEmpty());
    }

    /**
     * 异步请求（SSE、DeferredResult）不能在首次分派返回时记日志，否则状态码和耗时都是错的；必须在异步完成时记一次。
     */
    @Test
    void logsAsyncRequestOnceOnCompletionWithFinalStatusAndFullDuration() throws Exception {
        Logger accessLogger = (Logger) LoggerFactory.getLogger("ACCESS_LOG");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        accessLogger.addAppender(appender);
        try {
            AccessLogFilter filter = new AccessLogFilter("test-service", "test");
            MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/stream");
            request.setAsyncSupported(true);
            MockHttpServletResponse response = new MockHttpServletResponse();
            AsyncContext[] started = new AsyncContext[1];

            filter.doFilter(request, response, (currentRequest, currentResponse) ->
                    started[0] = currentRequest.startAsync(currentRequest, currentResponse));

            assertThat(appender.list).isEmpty();

            Thread.sleep(30);
            response.setStatus(503);
            started[0].complete();

            assertThat(appender.list).hasSize(1);
            String message = appender.list.get(0).getFormattedMessage();
            assertThat(message).contains("status=503").contains("path=/api/stream");
            double totalMs = Double.parseDouble(message.replaceAll(".*total_ms=([0-9.]+).*", "$1"));
            assertThat(totalMs).isGreaterThanOrEqualTo(30.0);
        } finally {
            accessLogger.detachAppender(appender);
        }
    }

    /**
     * SSE 连接到期超时是客户端重连的正常流程，按 INFO 记录；普通异步请求超时仍按失败记 WARN。
     */
    @Test
    void sseTimeoutIsLoggedAsInfoWhileOtherAsyncTimeoutIsWarn() throws Exception {
        Logger accessLogger = (Logger) LoggerFactory.getLogger("ACCESS_LOG");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        accessLogger.addAppender(appender);
        try {
            assertThat(timeOutAsync(appender, "text/event-stream;charset=UTF-8"))
                    .isEqualTo(ch.qos.logback.classic.Level.INFO);
            assertThat(timeOutAsync(appender, "application/json"))
                    .isEqualTo(ch.qos.logback.classic.Level.WARN);
        } finally {
            accessLogger.detachAppender(appender);
        }
    }

    private static ch.qos.logback.classic.Level timeOutAsync(ListAppender<ILoggingEvent> appender, String contentType)
            throws Exception {
        appender.list.clear();
        AccessLogFilter filter = new AccessLogFilter("test-service", "test");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/push/connect");
        request.setAsyncSupported(true);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AsyncContext[] started = new AsyncContext[1];
        filter.doFilter(request, response, (currentRequest, currentResponse) ->
                started[0] = currentRequest.startAsync(currentRequest, currentResponse));
        response.setContentType(contentType);
        org.springframework.mock.web.MockAsyncContext context = (org.springframework.mock.web.MockAsyncContext) started[0];
        for (jakarta.servlet.AsyncListener listener : context.getListeners()) {
            listener.onTimeout(new jakarta.servlet.AsyncEvent(context, request, response));
        }
        context.complete();
        assertThat(appender.list).hasSize(1);
        return appender.list.get(0).getLevel();
    }
}
