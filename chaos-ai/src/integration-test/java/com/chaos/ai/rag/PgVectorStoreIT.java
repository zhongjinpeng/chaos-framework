package com.chaos.ai.rag;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.ai.jdbc.JdbcPromptRepository;
import com.chaos.ai.jdbc.PgVectorStore;
import com.chaos.ai.prompt.PromptRelease;
import com.chaos.ai.prompt.PromptTemplate;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 真实 pgvector 上的建表脚本、租户与权限过滤、替换与删除，以及提示词表。
 *
 * @author Michael
 * @since 4.4.0
 */
@Testcontainers
class PgVectorStoreIT {

    private static final int DIMENSIONS = 1024;

    @Container
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("pgvector/pgvector:0.8.1-pg17").asCompatibleSubstituteFor("postgres"));

    private static JdbcTemplate jdbc;
    private static PgVectorStore store;

    @BeforeAll
    static void createSchema() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(),
                POSTGRES.getUsername(), POSTGRES.getPassword());
        for (int i = 0; i < 2; i++) {
            // 执行两次，确认脚本可以重复执行
            new ResourceDatabasePopulator(new ClassPathResource("db/chaos-ai-knowledge-schema-postgresql.sql"),
                    new ClassPathResource("db/chaos-ai-prompt-schema-postgresql.sql")).execute(dataSource);
        }
        jdbc = new JdbcTemplate(dataSource);
        store = new PgVectorStore(jdbc, new TransactionTemplate(new DataSourceTransactionManager(dataSource)), null,
                true);
    }

    @Test
    void searchShouldIsolateTenantAndReaders() {
        VectorStore.Collection t1 = new VectorStore.Collection("t1", "acl", "s");
        VectorStore.Collection t2 = new VectorStore.Collection("t2", "acl", "s");
        store.replace(t1, "public", List.of(entry("public", Set.of("*"), Map.of("lang", "zh"), 0)));
        store.replace(t1, "finance", List.of(entry("finance", Set.of("dept:9", "role:cfo"), Map.of(), 0)));
        store.replace(t1, "far", List.of(entry("far", Set.of("*"), Map.of(), 5)));
        store.replace(t2, "other", List.of(entry("other", Set.of("*"), Map.of(), 0)));

        assertThat(ids(t1, KnowledgeAccess.of("t1", Set.of("user:1")), Map.of(), 0.5)).containsExactly("public");
        assertThat(ids(t1, KnowledgeAccess.of("t1", Set.of("dept:9")), Map.of(), 0.5))
                .containsExactlyInAnyOrder("public", "finance");
        assertThat(ids(t1, new KnowledgeAccess("t1", Set.of(), true), Map.of(), -1))
                .containsExactlyInAnyOrder("public", "finance", "far").last().isEqualTo("far");
        assertThat(ids(t1, new KnowledgeAccess("t1", Set.of(), true), Map.of("lang", "zh"), -1))
                .containsExactly("public");
        assertThat(ids(t2, KnowledgeAccess.of("t2", Set.of()), Map.of(), -1)).containsExactly("other");
        assertThat(ids(new VectorStore.Collection("t1", "acl", "other-space"),
                new KnowledgeAccess("t1", Set.of(), true), Map.of(), -1)).as("换模型后旧向量不参与检索").isEmpty();
    }

    @Test
    void readersWithSpecialCharactersShouldBeStoredAndMatchedLiterally() {
        VectorStore.Collection collection = new VectorStore.Collection("t1", "escape", "s");
        String reader = "role:a\"b\\c,{d} 'e'";
        store.replace(collection, "d", List.of(entry("d", Set.of(reader), Map.of("k\"", "v'\\"), 0)));
        assertThat(ids(collection, KnowledgeAccess.of("t1", Set.of(reader)), Map.of("k\"", "v'\\"), 0))
                .containsExactly("d");
        assertThat(ids(collection, KnowledgeAccess.of("t1", Set.of("role:a")), Map.of(), 0)).isEmpty();
        KnowledgeChunk chunk = store.search(new VectorStore.Query(collection, KnowledgeAccess.of("t1", Set.of(reader)),
                vector(0), Map.of(), 1, 0)).getFirst().chunk();
        assertThat(chunk.readers()).containsExactly(reader);
        assertThat(chunk.metadata()).containsEntry("k\"", "v'\\");
    }

    @Test
    void replaceShouldRemoveOldChunksAndDeleteShouldReportCount() {
        VectorStore.Collection collection = new VectorStore.Collection("t1", "replace", "s");
        KnowledgeAccess all = new KnowledgeAccess("t1", Set.of(), true);
        store.replace(collection, "d", List.of(entry("d", 0, 0), entry("d", 1, 1), entry("d", 2, 2)));
        store.replace(collection, "d", List.of(entry("d", 0, 3)));
        assertThat(store.search(new VectorStore.Query(collection, all, vector(3), Map.of(), 10, -1))).hasSize(1)
                .first().satisfies(hit -> assertThat(hit.score()).isCloseTo(1, org.assertj.core.data.Offset.offset(1e-4)));
        assertThat(store.delete(collection, "d")).isEqualTo(1);
        assertThat(store.delete(collection, "d")).isZero();
    }

    /**
     * 只有极少数文档可见时，普通 HNSW 检索会先取近邻再过滤而返回不足，迭代扫描应补足。
     */
    @Test
    void selectivePermissionShouldStillReturnEnoughResults() {
        VectorStore.Collection collection = new VectorStore.Collection("t1", "selective", "s");
        List<VectorStore.Entry> hidden = new ArrayList<>();
        for (int i = 0; i < 600; i++) {
            float[] vector = vector(0);
            vector[1 + i % 1000] += 0.05f;
            hidden.add(new VectorStore.Entry(new KnowledgeChunk("hidden", i, "", "x", "", Set.of("user:other"),
                    Map.of()), vector));
        }
        store.replace(collection, "hidden", hidden);
        for (int i = 0; i < 5; i++) {
            float[] vector = vector(0);
            vector[10 + i] += 0.8f;
            store.replace(collection, "mine-" + i, List.of(new VectorStore.Entry(new KnowledgeChunk("mine-" + i, 0, "",
                    "x", "", Set.of("user:me"), Map.of()), vector)));
        }
        jdbc.execute("analyze chaos_ai_knowledge_chunk");
        assertThat(ids(collection, KnowledgeAccess.of("t1", Set.of("user:me")), Map.of(), 0)).hasSize(5);
    }

    @Test
    void promptRepositoryShouldVersionAndPublish() {
        JdbcPromptRepository repository = new JdbcPromptRepository(jdbc, Duration.ZERO, Clock.systemUTC());
        repository.add(new PromptTemplate("service", "v1", "一"), "admin");
        repository.add(new PromptTemplate("service", "v2", "二"), "admin");
        repository.publish("service", PromptRelease.of("v1"), "admin");
        repository.publish("service", new PromptRelease("v1", "v2", 20), "admin");
        assertThat(repository.release("service")).contains(new PromptRelease("v1", "v2", 20));
        assertThat(repository.find("service", "v2")).get().extracting(PromptTemplate::content).isEqualTo("二");
        assertThat(repository.versions("service")).containsExactlyInAnyOrder("v1", "v2");
    }

    private static List<String> ids(VectorStore.Collection collection, KnowledgeAccess access,
                                    Map<String, String> metadata, double minScore) {
        return store.search(new VectorStore.Query(collection, access, vector(0), metadata, 10, minScore)).stream()
                .map(hit -> hit.chunk().documentId()).toList();
    }

    private static VectorStore.Entry entry(String id, Set<String> readers, Map<String, String> metadata, int axis) {
        return new VectorStore.Entry(new KnowledgeChunk(id, 0, "标题", "内容", "", readers, metadata), vector(axis));
    }

    private static VectorStore.Entry entry(String id, int index, int axis) {
        return new VectorStore.Entry(new KnowledgeChunk(id, index, "", "内容" + index, "", Set.of("*"), Map.of()),
                vector(axis));
    }

    private static float[] vector(int axis) {
        float[] vector = new float[DIMENSIONS];
        vector[axis] = 1;
        return vector;
    }
}
