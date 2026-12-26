package com.chaos.autoconfigure.ai;

import com.chaos.ai.ChatModels;

/**
 * 在运行期按给定配置创建模型，用于模型由管理员在页面上维护的应用。创建出的模型与 {@code chaos.ai} 里配置的一样，
 * 带有调用观测、审计、价格与每日配额。
 *
 * <p>只读取 {@code providers}、{@code models}、{@code default-model} 与 {@code masking}。返回的对象由调用方关闭；
 * {@link ChatModels#close()} 会中断进行中的请求，替换时应等旧请求结束后再关闭。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
@FunctionalInterface
public interface ChatModelsFactory {

    /**
     * 创建模型。
     *
     * @throws com.chaos.core.diagnostic.ChaosDiagnosticException 配置不正确
     */
    ChatModels create(ChaosAiProperties properties);
}
