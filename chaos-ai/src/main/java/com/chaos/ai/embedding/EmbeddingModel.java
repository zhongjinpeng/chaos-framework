package com.chaos.ai.embedding;

import com.chaos.ai.AiException;

import java.util.List;

/**
 * 向量模型端口：把文本转换为向量，用于语义检索。实现必须线程安全。
 *
 * @author Michael
 * @since 4.4.0
 */
public interface EmbeddingModel {

    /**
     * 向量空间标识，由模型 ID 与维度组成。不同标识的向量不能互相比较，更换模型或维度后必须重建索引。
     */
    String space();

    /**
     * 批量转换，结果与输入一一对应。超过厂商单次上限时由实现自动分批。
     *
     * @throws AiException 调用失败
     */
    List<float[]> embed(List<String> texts);

    /**
     * 转换单个文本。
     */
    default float[] embed(String text) {
        return embed(List.of(text)).getFirst();
    }
}
