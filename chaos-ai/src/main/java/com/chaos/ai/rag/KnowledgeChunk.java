package com.chaos.ai.rag;

import java.util.Map;
import java.util.Set;

/**
 * 文档切分后的片段，检索的最小单位。
 *
 * @param documentId 所属文档 ID
 * @param index      片段序号，从 0 开始
 * @param title      文档标题
 * @param content    片段内容
 * @param source     文档来源
 * @param readers    允许检索的标识，与文档一致
 * @param metadata   自定义属性，与文档一致
 * @author Michael
 * @since 4.4.0
 */
public record KnowledgeChunk(String documentId, int index, String title, String content, String source,
                             Set<String> readers, Map<String, String> metadata) {

    public KnowledgeChunk {
        readers = Set.copyOf(readers);
        metadata = Map.copyOf(metadata);
    }
}
