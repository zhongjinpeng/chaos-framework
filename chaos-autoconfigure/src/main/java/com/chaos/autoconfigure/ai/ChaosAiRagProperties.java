package com.chaos.autoconfigure.ai;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 知识库配置。
 *
 * <pre>
 * chaos:
 *   ai:
 *     rag:
 *       enabled: true
 *       store: pgvector
 *       knowledge-bases:
 *         handbook:
 *           embedding: default
 *           description: 员工手册与报销制度
 * </pre>
 *
 * @author Michael
 * @since 4.4.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.ai.rag")
public class ChaosAiRagProperties {

    /**
     * 是否启用知识库。
     */
    private boolean enabled;

    /**
     * 向量存储。{@code memory} 只适合开发，生产环境启动时拒绝。
     */
    @NotNull
    private Store store = Store.MEMORY;

    /**
     * pgvector 表名，支持 {@code schema.table}；表结构见 {@code db/chaos-ai-knowledge-schema-postgresql.sql}。
     */
    @NotBlank
    private String tableName = "chaos_ai_knowledge_chunk";

    /**
     * 是否开启 HNSW 迭代扫描，避免按权限过滤后结果不足；需要 pgvector 0.8 及以上。
     */
    private boolean iterativeScan = true;

    /**
     * 检索时是否必须有租户。单租户系统设为 {@code false}；多租户系统关闭会让没有租户的请求访问公共空间。
     */
    private boolean tenantRequired = true;

    /**
     * 可以检索租户内全部文档的角色，仍受租户隔离约束。
     */
    private List<String> unrestrictedRoles = new ArrayList<>();

    /**
     * 知识库，key 为名称，通过 {@code KnowledgeBases.get(name)} 获取。
     */
    @NotNull
    private Map<String, @Valid Knowledge> knowledgeBases = new LinkedHashMap<>();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public Store getStore() {
        return store;
    }

    public void setStore(Store store) {
        this.store = store;
    }

    public String getTableName() {
        return tableName;
    }

    public void setTableName(String tableName) {
        this.tableName = tableName;
    }

    public boolean isIterativeScan() {
        return iterativeScan;
    }

    public void setIterativeScan(boolean iterativeScan) {
        this.iterativeScan = iterativeScan;
    }

    public boolean isTenantRequired() {
        return tenantRequired;
    }

    public void setTenantRequired(boolean tenantRequired) {
        this.tenantRequired = tenantRequired;
    }

    public List<String> getUnrestrictedRoles() {
        return unrestrictedRoles;
    }

    public void setUnrestrictedRoles(List<String> unrestrictedRoles) {
        this.unrestrictedRoles = unrestrictedRoles == null ? new ArrayList<>() : unrestrictedRoles;
    }

    public Map<String, @Valid Knowledge> getKnowledgeBases() {
        return knowledgeBases;
    }

    public void setKnowledgeBases(Map<String, Knowledge> knowledgeBases) {
        this.knowledgeBases = knowledgeBases == null ? new LinkedHashMap<>() : knowledgeBases;
    }

    /**
     * 向量存储。
     */
    public enum Store {
        /** 进程内，逐条比较，重启后清空。 */
        MEMORY,
        /** PostgreSQL 的 pgvector 扩展。 */
        PGVECTOR
    }

    /**
     * 一个知识库。
     */
    public static class Knowledge {

        /**
         * 使用的向量模型（{@code chaos.ai.embeddings} 下的 key）。更换模型后需要重新索引全部文档。
         */
        @NotBlank
        private String embedding;

        /**
         * 片段最大字符数。
         */
        @Positive
        private int chunkChars = 800;

        /**
         * 相邻片段的重叠字符数，必须小于片段字符数的一半。
         */
        @PositiveOrZero
        private int chunkOverlapChars = 100;

        /**
         * 最低余弦相似度，低于该值的片段不返回。不同向量模型的分布不同，应按实际数据调整。
         */
        @DecimalMin("-1.0")
        @DecimalMax("1.0")
        private double minScore = 0.3;

        /**
         * 包含什么内容。填写后注册为工具，助手可以在 {@code tools} 中引用；不填则只能由代码检索。
         */
        private String description;

        /**
         * 工具名称，默认为 {@code search_<知识库名>}。
         */
        private String toolName;

        /**
         * 工具每次返回的片段数。
         */
        @Positive
        private int topK = 5;

        public String getEmbedding() {
            return embedding;
        }

        public void setEmbedding(String embedding) {
            this.embedding = embedding;
        }

        public int getChunkChars() {
            return chunkChars;
        }

        public void setChunkChars(int chunkChars) {
            this.chunkChars = chunkChars;
        }

        public int getChunkOverlapChars() {
            return chunkOverlapChars;
        }

        public void setChunkOverlapChars(int chunkOverlapChars) {
            this.chunkOverlapChars = chunkOverlapChars;
        }

        public double getMinScore() {
            return minScore;
        }

        public void setMinScore(double minScore) {
            this.minScore = minScore;
        }

        public String getDescription() {
            return description;
        }

        public void setDescription(String description) {
            this.description = description;
        }

        public String getToolName() {
            return toolName;
        }

        public void setToolName(String toolName) {
            this.toolName = toolName;
        }

        public int getTopK() {
            return topK;
        }

        public void setTopK(int topK) {
            this.topK = topK;
        }
    }
}
