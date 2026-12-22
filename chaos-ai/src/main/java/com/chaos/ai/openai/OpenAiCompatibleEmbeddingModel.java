package com.chaos.ai.openai;

import com.chaos.ai.AiErrorCode;
import com.chaos.ai.AiException;
import com.chaos.ai.embedding.EmbeddingModel;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 调用 OpenAI 兼容的 {@code /embeddings} 接口（通义千问、智谱、vLLM、Ollama、Xinference 等）。不做重试。
 *
 * @author Michael
 * @since 4.4.0
 */
public class OpenAiCompatibleEmbeddingModel implements EmbeddingModel, AutoCloseable {

    private static final int MAX_ERROR_BYTES = 64 * 1024;

    private final OpenAiCompatibleOptions options;
    private final OpenAiCompatibleCodec codec;
    private final Integer dimensions;
    private final int batchSize;
    private final HttpClient httpClient;

    /**
     * @param options    连接参数，只使用地址、凭证、模型 ID、超时与响应上限
     * @param dimensions 要求的向量维度，{@code null} 表示不发送该参数、使用模型默认维度
     * @param batchSize  单次请求的最大文本数，各厂商上限不同（通义千问为 10）
     */
    public OpenAiCompatibleEmbeddingModel(OpenAiCompatibleOptions options, Integer dimensions, int batchSize) {
        this.options = Objects.requireNonNull(options, "options");
        if (dimensions != null && dimensions <= 0) {
            throw new IllegalArgumentException("dimensions must be positive");
        }
        if (batchSize <= 0) {
            throw new IllegalArgumentException("batchSize must be positive");
        }
        this.codec = new OpenAiCompatibleCodec(options);
        this.dimensions = dimensions;
        this.batchSize = batchSize;
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(options.connectTimeout())
                .build();
    }

    @Override
    public String space() {
        return dimensions == null ? options.modelId() : options.modelId() + ":" + dimensions;
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        List<float[]> result = new ArrayList<>(texts.size());
        for (int from = 0; from < texts.size(); from += batchSize) {
            result.addAll(embedBatch(texts.subList(from, Math.min(from + batchSize, texts.size()))));
        }
        return result;
    }

    private List<float[]> embedBatch(List<String> texts) {
        ObjectNode body = OpenAiCompatibleCodec.mapper().createObjectNode();
        body.put("model", options.modelId());
        ArrayNode input = body.putArray("input");
        texts.forEach(input::add);
        body.put("encoding_format", "float");
        if (dimensions != null) {
            body.put("dimensions", dimensions);
        }
        byte[] response = send(OpenAiCompatibleCodec.mapper().writeValueAsBytes(body));
        JsonNode data = codec.readTree(response).path("data");
        float[][] vectors = new float[texts.size()][];
        for (int i = 0; i < data.size(); i++) {
            JsonNode item = data.get(i);
            int index = item.path("index").asInt(i);
            if (index < 0 || index >= vectors.length) {
                throw invalid("unexpected embedding index " + index);
            }
            vectors[index] = vector(item.path("embedding"));
        }
        if (Arrays.stream(vectors).anyMatch(Objects::isNull)) {
            throw invalid("expected " + texts.size() + " embeddings, got " + data.size());
        }
        return Arrays.asList(vectors);
    }

    private float[] vector(JsonNode node) {
        if (!node.isArray() || node.isEmpty() || dimensions != null && node.size() != dimensions) {
            throw invalid("unexpected embedding size " + node.size()
                    + (dimensions == null ? "" : ", expected " + dimensions));
        }
        float[] vector = new float[node.size()];
        for (int i = 0; i < vector.length; i++) {
            vector[i] = node.get(i).floatValue();
        }
        return vector;
    }

    private byte[] send(byte[] body) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(options.embeddingsUri())
                .timeout(options.readTimeout())
                .header("Content-Type", "application/json")
                .header("Accept", "application/json");
        options.headers().forEach(builder::header);
        if (options.apiKey() != null) {
            builder.header("Authorization", "Bearer " + options.apiKey());
        }
        CompletableFuture<HttpResponse<byte[]>> future = httpClient.sendAsync(
                builder.POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(),
                response -> new BoundedBodySubscriber(
                        response.statusCode() >= 400 ? MAX_ERROR_BYTES : options.maxResponseBytes(),
                        response.statusCode() >= 400));
        try {
            HttpResponse<byte[]> response = future.get(options.readTimeout().toMillis(), TimeUnit.MILLISECONDS);
            if (response.statusCode() >= 400) {
                throw codec.error(response.statusCode(), response.body());
            }
            return response.body();
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new AiException(AiErrorCode.AI_TIMEOUT, options.provider(), 0,
                    "no complete response within " + options.readTimeout(), e);
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new AiException(AiErrorCode.AI_UNAVAILABLE, options.provider(), 0, "interrupted", e);
        } catch (ExecutionException e) {
            throw OpenAiCompatibleChatModel.transportError(options.provider(), e.getCause());
        }
    }

    private AiException invalid(String detail) {
        return new AiException(AiErrorCode.AI_PROVIDER_ERROR, options.provider(), 200, detail, null);
    }

    /**
     * 关闭连接池。
     */
    @Override
    public void close() {
        httpClient.shutdownNow();
    }
}
