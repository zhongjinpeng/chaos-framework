package com.chaos.ai.rag;

import java.util.List;
import java.util.Map;

/**
 * 向量存储端口。实现必须在存储侧完成租户与可见标识过滤，不能取回后再过滤：
 * 后者会让无权访问的内容离开存储，并使返回条数不足。
 *
 * @author Michael
 * @since 4.4.0
 */
public interface VectorStore {

    /**
     * 原子替换一个文档的全部片段；检索不会看到新旧混合的内容。{@code entries} 为空时等同删除。
     */
    void replace(Collection collection, String documentId, List<Entry> entries);

    /**
     * 删除一个文档在所有向量空间中的片段。
     *
     * @return 删除的片段数
     */
    int delete(Collection collection, String documentId);

    /**
     * 按相似度降序检索。
     */
    List<KnowledgeHit> search(Query query);

    /**
     * 片段所在的集合。
     *
     * @param tenantId      租户
     * @param knowledgeBase 知识库名称
     * @param space         向量空间，见 {@code EmbeddingModel.space()}
     */
    record Collection(String tenantId, String knowledgeBase, String space) {
    }

    /**
     * 片段与向量。
     */
    record Entry(KnowledgeChunk chunk, float[] vector) {
    }

    /**
     * 检索条件。
     *
     * @param collection 集合，租户必须等于 {@code access} 的租户
     * @param access     访问范围
     * @param vector     查询向量
     * @param metadata   属性等值过滤，空表示不过滤
     * @param topK       最大返回条数
     * @param minScore   最低相似度
     */
    record Query(Collection collection, KnowledgeAccess access, float[] vector, Map<String, String> metadata,
                 int topK, double minScore) {

        public Query {
            if (!collection.tenantId().equals(access.tenantId())) {
                throw new IllegalArgumentException("collection tenant must match the access tenant");
            }
            if (topK < 1) {
                throw new IllegalArgumentException("topK must be positive");
            }
            metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
        }
    }
}
