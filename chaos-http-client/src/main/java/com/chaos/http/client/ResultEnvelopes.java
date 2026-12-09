package com.chaos.http.client;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Set;

/**
 * 判断下游 JSON 响应是否为框架统一结果信封，{@link ServiceHttpClient} 与 {@link ServiceRestClients} 共用同一判定，
 * 避免同一响应在不同客户端下解包结果不一致。
 *
 * <p>只有含非空 {@code code} 且满足以下任一条件的对象才视为信封：含 {@code data}；含 {@code traceId}；
 * 含 {@code message} 且 {@code code} 不是成功码（失败响应可以没有 {@code data}）。业务 DTO 自身恰好有
 * {@code code} 字段（如字典项、地区编码）时不会被误判后丢弃其余字段。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ResultEnvelopes {

    /**
     * 视为成功的信封错误码。
     */
    public static final Set<String> SUCCESS_CODES = Set.of("0", "200", "SUCCESS");

    private ResultEnvelopes() {
    }

    /**
     * 判断 JSON 节点是否为统一结果信封。
     *
     * @param tree 已解析的响应 JSON，可为 {@code null}
     * @return 是信封时返回 {@code true}
     */
    public static boolean isResultEnvelope(JsonNode tree) {
        if (tree == null || !tree.isObject() || !tree.hasNonNull("code")) {
            return false;
        }
        return tree.has("data")
                || tree.has("traceId")
                || (tree.has("message") && !SUCCESS_CODES.contains(tree.path("code").asText()));
    }
}
