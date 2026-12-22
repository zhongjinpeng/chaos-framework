package com.chaos.ai.rag;

import com.chaos.ai.embedding.EmbeddingModel;
import com.chaos.core.annotation.Beta;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 知识库：切分、向量化并索引文档，按访问者的租户与权限检索。
 *
 * <p>索引会调用向量模型，不要放在数据库事务内；文档权限变化后需要重新索引该文档。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
@Beta
public final class KnowledgeBase {

    private final String name;
    private final EmbeddingModel embeddingModel;
    private final VectorStore vectorStore;
    private final KnowledgeAccessResolver accessResolver;
    private final TextSplitter splitter;
    private final double minScore;

    /**
     * @param name           知识库名称
     * @param embeddingModel 向量模型，索引与检索使用同一个
     * @param vectorStore    向量存储
     * @param accessResolver 访问范围解析
     * @param splitter       切分方式
     * @param minScore       最低相似度，低于该值视为不相关；合适的取值取决于向量模型，需用真实问题校准
     */
    public KnowledgeBase(String name, EmbeddingModel embeddingModel, VectorStore vectorStore,
                         KnowledgeAccessResolver accessResolver, TextSplitter splitter, double minScore) {
        if (name == null || !name.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new IllegalArgumentException("invalid knowledge base name: " + name);
        }
        this.name = name;
        this.embeddingModel = Objects.requireNonNull(embeddingModel, "embeddingModel");
        this.vectorStore = Objects.requireNonNull(vectorStore, "vectorStore");
        this.accessResolver = Objects.requireNonNull(accessResolver, "accessResolver");
        this.splitter = Objects.requireNonNull(splitter, "splitter");
        this.minScore = minScore;
    }

    public String name() {
        return name;
    }

    /**
     * 在当前租户下索引文档，已存在时替换。
     *
     * @return 片段数
     */
    public int index(KnowledgeDocument document) {
        return index(accessResolver.current().tenantId(), document);
    }

    /**
     * 在指定租户下索引文档，用于没有请求上下文的后台任务。
     *
     * @return 片段数
     */
    public int index(String tenantId, KnowledgeDocument document) {
        List<String> contents = splitter.split(document.content());
        // 标题参与向量化，片段正文脱离标题后常常缺少主题词
        List<float[]> vectors = contents.isEmpty() ? List.of() : embeddingModel.embed(contents.stream()
                .map(content -> document.title().isBlank() ? content : document.title() + "\n" + content).toList());
        List<VectorStore.Entry> entries = new ArrayList<>(contents.size());
        for (int i = 0; i < contents.size(); i++) {
            entries.add(new VectorStore.Entry(new KnowledgeChunk(document.id(), i, document.title(), contents.get(i),
                    document.source(), document.readers(), document.metadata()), vectors.get(i)));
        }
        vectorStore.replace(collection(tenantId), document.id(), entries);
        return entries.size();
    }

    /**
     * 从当前租户删除文档。
     *
     * @return 删除的片段数
     */
    public int remove(String documentId) {
        return remove(accessResolver.current().tenantId(), documentId);
    }

    /**
     * 从指定租户删除文档。
     *
     * @return 删除的片段数
     */
    public int remove(String tenantId, String documentId) {
        return vectorStore.delete(collection(tenantId), documentId);
    }

    /**
     * 检索当前访问者可见的片段。
     *
     * @param question 问题
     * @param topK     最大返回条数
     */
    public List<KnowledgeHit> search(String question, int topK) {
        return search(question, topK, Map.of());
    }

    /**
     * 检索当前访问者可见且属性匹配的片段。
     */
    public List<KnowledgeHit> search(String question, int topK, Map<String, String> metadata) {
        if (question == null || question.isBlank()) {
            throw new IllegalArgumentException("question must not be blank");
        }
        // 先确定权限再调用向量模型：没有权限的请求不应产生费用
        KnowledgeAccess access = accessResolver.current();
        return vectorStore.search(new VectorStore.Query(collection(access.tenantId()), access,
                embeddingModel.embed(question), metadata, topK, minScore));
    }

    private VectorStore.Collection collection(String tenantId) {
        return new VectorStore.Collection(Objects.requireNonNull(tenantId, "tenantId"), name, embeddingModel.space());
    }
}
