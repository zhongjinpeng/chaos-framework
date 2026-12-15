package com.chaos.web.exception;

import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chaos.web.support.TestController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 全局异常处理器测试。
 */
class GlobalExceptionHandlerTest {

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new TestController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    /**
     * ResponseStatusException 应沿用自身状态码，而不是被兜底成 500。
     */
    @Test
    void shouldKeepStatusOfResponseStatusException() throws Exception {
        mockMvc.perform(get("/status"))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.code").value("COMMON_GONE"))
                .andExpect(content().string(not(containsString("secret"))));
    }

    /**
     * 5xx 业务异常不能把内部信息回显给调用方。
     */
    @Test
    void shouldHideInternalMessageForServerErrors() throws Exception {
        mockMvc.perform(get("/server-error"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("COMMON_INTERNAL_ERROR"))
                .andExpect(jsonPath("$.message").value("internal server error"))
                .andExpect(content().string(not(containsString("password"))));
    }

    /**
     * HTTP 405 与语义错误码独立返回。
     */
    @Test
    void shouldUseConsistentMethodNotAllowedCode() throws Exception {
        mockMvc.perform(put("/limited"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value("COMMON_METHOD_NOT_ALLOWED"));
    }

    /**
     * 缺少必填请求头返回 400，文案来自框架资源包的根（英文）条目。
     */
    @Test
    void shouldMapMissingHeaderToBadRequest() throws Exception {
        mockMvc.perform(get("/header"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Missing required request header: X-Required"));
    }

    /**
     * 框架内置提示按 {@code Accept-Language} 切换语言。
     *
     * <p>这一条是本次国际化改造的核心验收点：改造前无论客户端声明什么语言，拿到的都是同一段硬编码中文。</p>
     */
    @Test
    void shouldLocalizeBuiltInMessageByAcceptLanguage() throws Exception {
        mockMvc.perform(get("/header").header(HttpHeaders.ACCEPT_LANGUAGE, "zh-CN"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("缺少必填请求头：X-Required"));

        mockMvc.perform(get("/header").header(HttpHeaders.ACCEPT_LANGUAGE, "en-US"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Missing required request header: X-Required"));
    }

    /**
     * 错误码默认文案同样参与国际化，不再出现"错误码英文、参数提示中文"的混杂响应。
     */
    @Test
    void shouldLocalizeErrorCodeMessage() throws Exception {
        mockMvc.perform(get("/server-error").header(HttpHeaders.ACCEPT_LANGUAGE, "zh-CN"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.message").value("服务内部错误"));
    }

    /**
     * 4xx {@code BizException(ErrorCode)} 携带默认错误码文案时，应按 {@code Accept-Language} 正常国际化。
     */
    @Test
    void shouldLocalize4xxBizExceptionWithDefaultErrorCodeMessage() throws Exception {
        mockMvc.perform(get("/biz-too-many-requests").header(HttpHeaders.ACCEPT_LANGUAGE, "zh-CN"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("COMMON_TOO_MANY_REQUESTS"))
                .andExpect(jsonPath("$.message").value("请求过于频繁，请稍后重试"));

        mockMvc.perform(get("/biz-too-many-requests").header(HttpHeaders.ACCEPT_LANGUAGE, "en-US"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("COMMON_TOO_MANY_REQUESTS"))
                .andExpect(jsonPath("$.message").value("too many requests"));
    }

    /**
     * 未知异常返回 500 且不泄露异常原文。
     */
    @Test
    void shouldReturnGenericInternalErrorForUnknownException() throws Exception {
        mockMvc.perform(get("/boom"))
                .andExpect(status().isInternalServerError())
                .andExpect(content().string(not(containsString("boom"))));
    }

    /**
     * 未知参数异常可能来自内部数据损坏，返回固定 500。
     */
    @Test
    void shouldMapUnclassifiedIllegalArgumentToInternalError() throws Exception {
        mockMvc.perform(get("/invalid-argument"))
                .andExpect(status().isInternalServerError())
                .andExpect(content().string(not(containsString("quantities must be positive"))));
    }

    @Test
    void malformedBodyDoesNotLogRejectedValue() {
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(GlobalExceptionHandler.class);
        var appender = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            new GlobalExceptionHandler().handleMessageNotReadable(new org.springframework.http.converter.HttpMessageNotReadableException(
                    "SECRET body", new IllegalArgumentException("SECRET password"), new org.springframework.mock.http.MockHttpInputMessage(new byte[0])));
            org.assertj.core.api.Assertions.assertThat(appender.list).isNotEmpty().allSatisfy(event ->
                    org.assertj.core.api.Assertions.assertThat(event.getFormattedMessage()).doesNotContain("SECRET"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    /**
     * 405 必须带 Allow 响应头。
     */
    @Test
    void shouldIncludeAllowHeaderOnMethodNotAllowed() throws Exception {
        mockMvc.perform(put("/limited"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .exists(HttpHeaders.ALLOW));
    }

    /**
     * 客户端断开不是服务端故障：不写响应体、不记 ERROR。
     */
    @Test
    void shouldIgnoreClientAbort() throws Exception {
        var handler = new GlobalExceptionHandler();
        org.assertj.core.api.Assertions.assertThat(handler.handleException(
                new org.springframework.web.context.request.async.AsyncRequestNotUsableException("gone"))).isNull();
        org.assertj.core.api.Assertions.assertThat(handler.handleException(
                new RuntimeException(new org.springframework.web.context.request.async.AsyncRequestNotUsableException(
                        "gone", new java.io.IOException("Broken pipe")))))
                .isNull();
        // 服务端依赖（JDBC、Redis、下游 HTTP）的 broken pipe 被包装后仍按 500 处理
        org.assertj.core.api.Assertions.assertThat(handler.handleException(
                new RuntimeException(new java.io.IOException("Broken pipe")))).isNotNull();
        // 顶层 IO 异常只在响应已提交时视为客户端断开
        org.assertj.core.api.Assertions.assertThat(GlobalExceptionHandler.isClientAbort(
                new java.io.IOException("Broken pipe"), true)).isTrue();
        org.assertj.core.api.Assertions.assertThat(GlobalExceptionHandler.isClientAbort(
                new java.io.IOException("Broken pipe"), false)).isFalse();
        org.assertj.core.api.Assertions.assertThat(handler.handleException(new IllegalStateException("x")))
                .isNotNull();
    }
}
