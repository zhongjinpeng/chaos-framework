package com.chaos.ai.jdbc;

import com.chaos.ai.rag.KnowledgeChunk;
import com.chaos.ai.rag.KnowledgeHit;
import com.chaos.ai.rag.VectorStore;
import com.chaos.core.annotation.Beta;
import com.chaos.core.sql.SqlIdentifiers;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;

/**
 * PostgreSQL pgvector 向量存储，表结构见 {@code db/chaos-ai-knowledge-schema-postgresql.sql}。
 *
 * <p>租户、可见标识与属性过滤都在 SQL 中完成。HNSW 索引先取近邻再过滤，过滤条件很严时返回条数可能不足，
 * 因此默认开启 pgvector 0.8 的迭代扫描；使用更低版本时必须关闭。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
@Beta
public class PgVectorStore implements VectorStore {

    /** 默认表名。 */
    public static final String DEFAULT_TABLE_NAME = "chaos_ai_knowledge_chunk";

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private static final TypeReference<Map<String, String>> METADATA = new TypeReference<>() {
    };

    private final JdbcOperations jdbcOperations;
    private final TransactionOperations transactions;
    private final String tableName;
    private final boolean iterativeScan;

    /**
     * @param jdbcOperations JDBC 操作
     * @param transactions   管理同一数据源的事务
     * @param tableName      表名（支持 {@code schema.table}），为空时使用默认表名
     * @param iterativeScan  是否开启 HNSW 迭代扫描，需要 pgvector 0.8 及以上
     */
    public PgVectorStore(JdbcOperations jdbcOperations, TransactionOperations transactions, String tableName,
                         boolean iterativeScan) {
        this.jdbcOperations = Objects.requireNonNull(jdbcOperations, "jdbcOperations");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.tableName = SqlIdentifiers.tableName(tableName, DEFAULT_TABLE_NAME, "knowledge tableName");
        this.iterativeScan = iterativeScan;
    }

    @Override
    public void replace(Collection collection, String documentId, List<Entry> entries) {
        transactions.executeWithoutResult(status -> {
            // 同一文档并发重建时串行执行，避免两批片段交错
            jdbcOperations.query("select pg_advisory_xact_lock(hashtextextended(?, 0))", rs -> { },
                    String.join("|", tableName, collection.tenantId(), collection.knowledgeBase(), documentId));
            delete(collection, documentId);
            if (entries.isEmpty()) {
                return;
            }
            jdbcOperations.batchUpdate("insert into " + tableName + " (tenant_id, knowledge_base, document_id, "
                            + "chunk_index, title, content, source, readers, metadata, embedding_space, embedding) "
                            + "values (?, ?, ?, ?, ?, ?, ?, ?::text[], ?::jsonb, ?, ?::vector)",
                    entries.stream().map(entry -> {
                        KnowledgeChunk chunk = entry.chunk();
                        return new Object[] {collection.tenantId(), collection.knowledgeBase(), documentId,
                                chunk.index(), chunk.title(), chunk.content(), chunk.source(),
                                arrayLiteral(chunk.readers()), MAPPER.writeValueAsString(chunk.metadata()),
                                collection.space(), vectorLiteral(entry.vector())};
                    }).toList());
        });
    }

    @Override
    public int delete(Collection collection, String documentId) {
        return jdbcOperations.update("delete from " + tableName
                        + " where tenant_id = ? and knowledge_base = ? and document_id = ?",
                collection.tenantId(), collection.knowledgeBase(), documentId);
    }

    @Override
    public List<KnowledgeHit> search(Query query) {
        String vector = vectorLiteral(query.vector());
        List<Object> arguments = new ArrayList<>(List.of(vector, query.collection().tenantId(),
                query.collection().knowledgeBase(), query.collection().space()));
        StringBuilder sql = new StringBuilder("select document_id, chunk_index, title, content, source, readers, "
                + "metadata, 1 - (embedding <=> ?::vector) as score from ").append(tableName)
                .append(" where tenant_id = ? and knowledge_base = ? and embedding_space = ?");
        if (!query.access().unrestricted()) {
            sql.append(" and readers && ?::text[]");
            arguments.add(arrayLiteral(query.access().readers()));
        }
        if (!query.metadata().isEmpty()) {
            sql.append(" and metadata @> ?::jsonb");
            arguments.add(MAPPER.writeValueAsString(query.metadata()));
        }
        sql.append(" order by embedding <=> ?::vector limit ?");
        arguments.add(vector);
        arguments.add(query.topK());
        List<KnowledgeHit> hits = transactions.execute(status -> {
            if (iterativeScan) {
                jdbcOperations.query("select set_config('hnsw.iterative_scan', 'strict_order', true)", rs -> { });
            }
            return jdbcOperations.query(sql.toString(), (rs, rowNum) -> hit(rs), arguments.toArray());
        });
        return hits == null ? List.of()
                : hits.stream().filter(hit -> hit.score() >= query.minScore()).toList();
    }

    private static KnowledgeHit hit(ResultSet rs) throws SQLException {
        Array readers = rs.getArray("readers");
        return new KnowledgeHit(new KnowledgeChunk(rs.getString("document_id"), rs.getInt("chunk_index"),
                rs.getString("title"), rs.getString("content"), rs.getString("source"),
                Set.of((String[]) readers.getArray()), MAPPER.readValue(rs.getString("metadata"), METADATA)),
                rs.getDouble("score"));
    }

    static String vectorLiteral(float[] vector) {
        StringJoiner joiner = new StringJoiner(",", "[", "]");
        for (float value : vector) {
            if (!Float.isFinite(value)) {
                throw new IllegalArgumentException("vector contains a non-finite value");
            }
            joiner.add(Float.toString(value));
        }
        return joiner.toString();
    }

    static String arrayLiteral(Set<String> values) {
        StringJoiner joiner = new StringJoiner(",", "{", "}");
        for (String value : values) {
            joiner.add('"' + value.replace("\\", "\\\\").replace("\"", "\\\"") + '"');
        }
        return joiner.toString();
    }
}
