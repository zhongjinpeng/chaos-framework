package com.chaos.web.reactive.xss;

/**
 * WebFlux 输入端 XSS 处理策略。
 *
 * @author Michael
 * @since 1.0.0
 */
public enum ReactiveXssMode {

    /**
     * 查询参数含 HTML 标签、{@code on*=} 事件属性或脚本伪协议时返回 {@code 400}，不修改合法输入（默认）。
     */
    REJECT,

    /**
     * 与 Servlet {@code chaos.web.xss-enabled=true} 一致：对查询参数、表单参数与非协议请求头做 HTML 实体转义后继续处理。
     */
    ESCAPE
}
