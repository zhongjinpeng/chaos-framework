package com.chaos.ai.rag;

/**
 * 检索命中的片段。
 *
 * @param chunk 片段
 * @param score 余弦相似度，越大越相关，最大为 1
 * @author Michael
 * @since 4.4.0
 */
public record KnowledgeHit(KnowledgeChunk chunk, double score) {
}
