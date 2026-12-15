package com.chaos.web.xss;

/**
 * 输入端 XSS 处理策略（{@code chaos.web.xss-mode}）。
 *
 * <p>Servlet 栈只实现 {@link #ESCAPE}；{@link #REJECT} 由 WebFlux 栈实现，两个栈共用同一个配置键。</p>
 *
 * @author Michael
 * @since 2.0.0
 */
public enum XssMode {

    /**
     * 检测查询参数中的 HTML 标签、事件属性与脚本伪协议并返回 400（WebFlux 栈默认值）。
     */
    REJECT,

    /**
     * 对查询参数、表单参数与非协议请求头做 HTML 转义（Servlet 栈默认值，也是 Servlet 唯一支持的策略）。
     */
    ESCAPE
}
