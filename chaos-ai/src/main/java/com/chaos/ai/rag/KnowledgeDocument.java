package com.chaos.ai.rag;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 待索引的文档。
 *
 * @param id       文档 ID，在同一租户的同一知识库内唯一；重复索引会替换旧内容
 * @param title    标题，可以为空
 * @param content  纯文本或 Markdown 正文；PDF、Word 等格式需先提取文本
 * @param source   来源地址，展示引用时使用，可以为空
 * @param readers  允许检索的标识，见 {@link KnowledgeReaders}；不能为空，全员可见须显式写 {@link KnowledgeReaders#EVERYONE}
 * @param metadata 自定义属性，可在检索时按等值过滤
 * @author Michael
 * @since 4.4.0
 */
public record KnowledgeDocument(String id, String title, String content, String source, Set<String> readers,
                                Map<String, String> metadata) {

    public KnowledgeDocument {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("document id must not be blank");
        }
        Objects.requireNonNull(content, "content");
        title = title == null ? "" : title;
        source = source == null ? "" : source;
        readers = readers == null ? Set.of() : Set.copyOf(readers);
        if (readers.isEmpty()) {
            throw new IllegalArgumentException("document '" + id + "' has no readers, "
                    + "use KnowledgeReaders.EVERYONE to share it with the whole tenant");
        }
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }
}
