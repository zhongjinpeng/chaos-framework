package com.chaos.ai.tool;

import com.chaos.ai.ToolSpec;

/**
 * 可被模型调用的工具。
 *
 * @author Michael
 * @since 4.1.0
 */
public interface ToolCallback {

    /**
     * 发送给模型的工具定义。
     */
    ToolSpec spec();

    /**
     * 是否需要用户确认后才执行。
     */
    default boolean requiresConfirmation() {
        return false;
    }

    /**
     * 登记确认之前检查这次调用能不能执行，避免用户批准之后才发现参数有误。不能修改数据。
     *
     * <p>默认不检查。检查通过不代表执行一定成功：等待确认期间数据可能变化，{@link #call} 仍要自行校验。</p>
     *
     * @param argumentsJson 模型生成的参数（JSON 对象），不可信
     * @throws ToolArgumentException 参数不合法；错误信息会返回给模型，让它修正后重试
     * @since 4.4.0
     */
    default void check(String argumentsJson) {
    }

    /**
     * 执行工具。
     *
     * @param argumentsJson 模型生成的参数（JSON 对象），不可信
     * @return 返回给模型的结果，通常是 JSON
     * @throws ToolArgumentException 参数不合法；错误信息会返回给模型，让它修正后重试
     */
    String call(String argumentsJson);
}
