package com.chaos.ai.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.ai.AiException;
import com.chaos.ai.embedding.EmbeddingModel;
import com.chaos.ai.openai.OpenAiCompatibleEmbeddingModel;
import com.chaos.ai.openai.OpenAiCompatibleOptions;
import com.chaos.ai.testing.FakeModelServer;
import com.chaos.ai.tool.ToolArgumentException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * 知识库索引、租户与权限过滤、切分与向量模型适配。
 */
class KnowledgeBaseTest {

    private final InMemoryVectorStore store = new InMemoryVectorStore();
    private final AtomicReference<KnowledgeAccess> access =
            new AtomicReference<>(KnowledgeAccess.of("t1", Set.of(KnowledgeReaders.user("alice"))));
    private final KnowledgeBase knowledgeBase = knowledgeBase(new LetterEmbedding("letters"));

    @Test
    void searchShouldOnlyReturnChunksVisibleToTheCaller() {
        knowledgeBase.index(document("public", "refund policy", KnowledgeReaders.EVERYONE));
        knowledgeBase.index(document("alice", "refund for alice", KnowledgeReaders.user("alice")));
        knowledgeBase.index(document("hr", "refund for hr", KnowledgeReaders.dept("hr")));
        knowledgeBase.index("t2", document("other", "refund other tenant", KnowledgeReaders.EVERYONE));

        assertThat(found("refund")).containsExactlyInAnyOrder("public", "alice");

        access.set(KnowledgeAccess.of("t1", Set.of(KnowledgeReaders.dept("hr"))));
        assertThat(found("refund")).containsExactlyInAnyOrder("public", "hr");

        access.set(new KnowledgeAccess("t1", Set.of(), true));
        assertThat(found("refund")).containsExactlyInAnyOrder("public", "alice", "hr");

        access.set(KnowledgeAccess.of("t2", Set.of()));
        assertThat(found("refund")).containsExactly("other");
    }

    @Test
    void reindexShouldReplaceContentAndPermissions() {
        knowledgeBase.index(document("doc", "old refund", KnowledgeReaders.EVERYONE));
        knowledgeBase.index(document("doc", "new refund", KnowledgeReaders.user("bob")));
        assertThat(found("refund")).isEmpty();

        access.set(KnowledgeAccess.of("t1", Set.of(KnowledgeReaders.user("bob"))));
        assertThat(knowledgeBase.search("refund", 5)).singleElement()
                .satisfies(hit -> assertThat(hit.chunk().content()).isEqualTo("new refund"));
        assertThat(knowledgeBase.remove("doc")).isEqualTo(1);
        assertThat(found("refund")).isEmpty();
    }

    @Test
    void vectorsOfAnotherModelShouldNotBeCompared() {
        knowledgeBase.index(document("doc", "refund", KnowledgeReaders.EVERYONE));
        assertThat(knowledgeBase(new LetterEmbedding("other-model")).search("refund", 5)).isEmpty();
    }

    @Test
    void metadataAndDocumentReadersShouldBeEnforced() {
        knowledgeBase.index(new KnowledgeDocument("zh", "", "refund", "", Set.of("*"), Map.of("lang", "zh")));
        assertThat(knowledgeBase.search("refund", 5, Map.of("lang", "en"))).isEmpty();
        assertThat(knowledgeBase.search("refund", 5, Map.of("lang", "zh"))).hasSize(1);
        assertThatThrownBy(() -> new KnowledgeDocument("x", "", "c", "", Set.of(), Map.of()))
                .hasMessageContaining("has no readers");
        assertThatThrownBy(() -> new VectorStore.Query(new VectorStore.Collection("t2", "kb", "s"), access.get(),
                new float[] {1}, Map.of(), 1, 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void searchToolShouldReturnSourcesAndRejectBadArguments() {
        knowledgeBase.index(new KnowledgeDocument("doc", "退款", "refund in 7 days", "https://kb/doc", Set.of("*"),
                Map.of()));
        KnowledgeSearchTool tool = new KnowledgeSearchTool(knowledgeBase, "search_help", "Help center.", 3);

        assertThat(tool.call("{\"question\":\"refund\"}")).contains("https://kb/doc", "refund in 7 days");
        assertThatThrownBy(() -> tool.call("{}")).isInstanceOf(ToolArgumentException.class);
        assertThatThrownBy(() -> tool.call("oops")).isInstanceOf(ToolArgumentException.class);
    }

    @Test
    void splitterShouldPreferSentenceBoundariesAndCoverAllText() {
        TextSplitter splitter = new TextSplitter(60, 10);
        String text = "这是一个用来测试切分的句子，内容不重要。".repeat(10);
        List<String> chunks = splitter.split(text);
        assertThat(chunks).hasSizeGreaterThan(3).allMatch(chunk -> chunk.length() <= 60);
        assertThat(chunks.subList(0, chunks.size() - 1)).allMatch(chunk -> chunk.endsWith("。"));

        List<String> emoji = splitter.split("😀".repeat(100));
        assertThat(emoji).allMatch(chunk -> chunk.codePoints().allMatch(point -> point == 0x1F600));
        assertThat(splitter.split("  \n ")).isEmpty();
        assertThatThrownBy(() -> new TextSplitter(100, 50)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void openAiEmbeddingShouldBatchReorderAndValidateDimensions() throws Exception {
        try (FakeModelServer server = new FakeModelServer();
             OpenAiCompatibleEmbeddingModel model = new OpenAiCompatibleEmbeddingModel(
                     OpenAiCompatibleOptions.of("p", server.baseUrl(), "key", "m", "embed"), 2, 2)) {
            server.respond(exchange -> FakeModelServer.json(exchange, 200, server.requests().size() == 1
                    ? "{\"data\":[{\"index\":1,\"embedding\":[0,1]},{\"index\":0,\"embedding\":[1,0]}]}"
                    : "{\"data\":[{\"index\":0,\"embedding\":[0.5,0.5]}]}"));

            List<float[]> vectors = model.embed(List.of("a", "b", "c"));

            assertThat(vectors).hasSize(3);
            assertThat(vectors.get(0)).containsExactly(1f, 0f);
            assertThat(vectors.get(2)).containsExactly(0.5f, 0.5f);
            assertThat(server.requests()).hasSize(2);
            assertThat(server.lastRequest().path()).isEqualTo("/v1/embeddings");
            assertThat(server.lastRequest().body()).contains("\"dimensions\":2");
            assertThat(model.space()).isEqualTo("embed:2");

            server.respond(exchange -> FakeModelServer.json(exchange, 200, "{\"data\":[{\"embedding\":[1]}]}"));
            assertThatThrownBy(() -> model.embed("a")).isInstanceOf(AiException.class);
            server.respond(exchange -> FakeModelServer.json(exchange, 200, "{\"data\":[]}"));
            assertThatThrownBy(() -> model.embed("a")).isInstanceOf(AiException.class);
        }
    }

    private List<String> found(String question) {
        return knowledgeBase.search(question, 10).stream().map(hit -> hit.chunk().documentId()).toList();
    }

    private KnowledgeBase knowledgeBase(EmbeddingModel model) {
        return new KnowledgeBase("kb", model, store, access::get, new TextSplitter(200, 20), 0.1);
    }

    private static KnowledgeDocument document(String id, String content, String reader) {
        return new KnowledgeDocument(id, "", content, "", Set.of(reader), Map.of());
    }

    /**
     * 用字母频次作为向量，结果确定。
     */
    private record LetterEmbedding(String space) implements EmbeddingModel {

        @Override
        public List<float[]> embed(List<String> texts) {
            return texts.stream().map(text -> {
                float[] vector = new float[26];
                text.toLowerCase().chars().filter(c -> c >= 'a' && c <= 'z').forEach(c -> vector[c - 'a']++);
                return vector;
            }).toList();
        }
    }
}
