package com.chaos.http.client;

import tools.jackson.core.JacksonException;
import com.chaos.core.constant.ChaosHeaders;
import com.chaos.trace.TraceHeaders;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.TokenStreamFactory;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/**
 * 固定服务地址的受限 HTTP 客户端。
 *
 * <p>统一处理服务令牌、幂等键、响应信封解包、GET 网络失败重试一次和 401 刷新令牌；
 * 身份头、错误码翻译和响应上限由子类或构造参数决定，不绑定具体服务。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ServiceHttpClient {

    private final String baseUrl;

    private final String caller;

    private final ServiceTokenProvider tokens;

    private final RestClient client;

    private final ObjectMapper json;

    private final int maxResponseBytes;

    private final ServiceErrorTranslator errorTranslator;

    private volatile IdentityHeaderTargets identityHeaderTargets = IdentityHeaderTargets.defaults();

    /**
     * 创建固定服务地址的客户端。
     *
     * @param baseUrl 服务根地址
     * @param caller 调用方身份，供子类生成身份头与错误文案
     * @param tokens 服务令牌提供方
     * @param client 禁用重定向并设置超时的客户端，通常来自 {@link ServiceHttpClients#forTimeouts(int, int)}
     * @param json 与服务端协议一致的序列化器
     * @param maxResponseBytes 允许的最大响应字节数
     * @param errorTranslator 下游错误码翻译器
     */
    protected ServiceHttpClient(
            String baseUrl,
            String caller,
            ServiceTokenProvider tokens,
            RestClient client,
            ObjectMapper json,
            int maxResponseBytes,
            ServiceErrorTranslator errorTranslator) {
        ServiceHttpAddress.resolve(baseUrl, "/");
        if (caller == null || caller.isBlank()) {
            throw new IllegalArgumentException("服务调用方身份不能为空");
        }
        if (maxResponseBytes <= 0) {
            throw new IllegalArgumentException("响应上限必须为正数");
        }
        this.baseUrl = baseUrl;
        this.caller = caller;
        this.tokens = tokens;
        this.client = client;
        this.maxResponseBytes = maxResponseBytes;
        this.errorTranslator = errorTranslator;
        this.json = withMaxStringLength(json, maxResponseBytes);
    }

    /**
     * 以服务身份调用固定路径；POST 网络故障不自动重试，请求键仅作为对端幂等契约的载体。
     *
     * @param <T> 响应 data 的类型
     * @param path 以单个斜杠开始的服务路径
     * @param request 已由调用方完成业务授权的协议请求
     * @param type data 字段目标类型，保留泛型信息
     * @param requestKey 跨网络重试保持不变的幂等请求键
     * @param tenant 经调用方授权的资源实际归属租户
     * @param operator 操作人或系统身份
     * @return 解包后的 data，可为 {@code null}
     */
    public <T> T post(
            String path,
            Object request,
            ParameterizedTypeReference<T> type,
            String requestKey,
            String tenant,
            String operator) {
        return exchange(HttpMethod.POST, resolve(path), request, type, requestKey, tenant, operator);
    }

    /**
     * 以服务身份读取固定路径。
     *
     * @param <T> 响应 data 的类型
     * @param path 以单个斜杠开始的服务路径
     * @param type data 字段目标类型，保留泛型信息
     * @return 解包后的 data，可为 {@code null}
     */
    public <T> T get(String path, ParameterizedTypeReference<T> type) {
        return exchange(HttpMethod.GET, resolve(path), null, type, null, null, null);
    }

    /**
     * 以服务身份读取固定路径，并携带调用方身份头。
     *
     * @param <T> 响应 data 的类型
     * @param path 以单个斜杠开始的服务路径
     * @param type data 字段目标类型，保留泛型信息
     * @param tenant 经调用方授权的资源实际归属租户
     * @param operator 操作人或系统身份
     * @return 解包后的 data，可为 {@code null}
     */
    public <T> T get(
            String path, ParameterizedTypeReference<T> type, String tenant, String operator) {
        return exchange(HttpMethod.GET, resolve(path), null, type, null, tenant, operator);
    }

    /**
     * 以服务身份读取固定路径并附带查询参数。
     *
     * @param <T> 响应 data 的类型
     * @param path 以单个斜杠开始的服务路径，不含查询串
     * @param query 查询参数，按插入顺序编码
     * @param type data 字段目标类型，保留泛型信息
     * @return 解包后的 data，可为 {@code null}
     */
    public <T> T get(
            String path, Map<String, String> query, ParameterizedTypeReference<T> type) {
        return exchange(HttpMethod.GET, resolve(path, query), null, type, null, null, null);
    }

    private <T> T exchange(
            HttpMethod method,
            URI uri,
            Object request,
            ParameterizedTypeReference<T> type,
            String requestKey,
            String tenant,
            String operator) {
        HttpHeaders headers = new HttpHeaders();
        if (method == HttpMethod.POST) {
            headers.setContentType(MediaType.APPLICATION_JSON);
            if (requestKey != null && !requestKey.isBlank()) {
                headers.set("Idempotency-Key", requestKey);
            }
        }
        String token = tokens.token();
        if (token != null && !token.isBlank()) {
            headers.setBearerAuth(token);
        } else {
            token = null;
        }
        TraceHeaders.outgoingTrace().forEach((name, value) -> {
            if (!headers.containsHeader(name)) {
                headers.set(name, value);
            }
        });
        if (identityHeaderTargets.isInternal(uri)) {
            TraceHeaders.outgoingIdentity().forEach((name, value) -> {
                if (!headers.containsHeader(name)) {
                    headers.set(name, value);
                }
            });
        }
        addIdentityHeaders(headers, tenant, operator);
        for (int attempt = 0; ; attempt++) {
            try {
                byte[] response = send(method, uri, request, headers);
                if (response == null) {
                    throw new IllegalStateException("服务响应超过上限");
                }
                var tree = json.readTree(response);
                if (ResultEnvelopes.isResultEnvelope(tree)) {
                    String code = tree.path("code").asString();
                    if (!ResultEnvelopes.SUCCESS_CODES.contains(code)) {
                        throw errorTranslator.translate(code, tree.path("message").asString("服务调用失败"));
                    }
                    tree = tree.get("data");
                }
                if (tree == null || tree.isNull()) {
                    return null;
                }
                return json.convertValue(tree, json.constructType(type.getType()));
            } catch (ResourceAccessException ex) {
                if (method != HttpMethod.GET || attempt >= 1) {
                    throw ex;
                }
            } catch (HttpStatusCodeException ex) {
                if (ex.getStatusCode().value() == 401 && attempt == 0) {
                    // 只使本次携带的旧令牌失效：并发 401 时其他线程已刷新的新令牌不会被反复清掉
                    tokens.invalidate(token);
                    String refreshed = tokens.token();
                    if (refreshed != null && !refreshed.isBlank()) {
                        headers.setBearerAuth(refreshed);
                        token = refreshed;
                    } else {
                        headers.remove(HttpHeaders.AUTHORIZATION);
                        token = null;
                    }
                    continue;
                }
                // 错误体同样受响应上限约束；截断后的 JSON 无法解析，按原始 HTTP 异常抛出
                byte[] errorBody = ex.getResponseBodyAsByteArray();
                if (errorBody.length > maxResponseBytes) {
                    errorBody = Arrays.copyOf(errorBody, maxResponseBytes);
                }
                try {
                    var error = json.readTree(errorBody);
                    throw errorTranslator.translate(
                            error.path("code").asString(), error.path("message").asString("服务调用失败"));
                } catch (JacksonException malformed) {
                    throw ex;
                }
            } catch (JacksonException ex) {
                throw new IllegalStateException("服务响应格式错误", ex);
            }
        }
    }

    /**
     * 发送请求并按上限读取响应体；exchange 不经过客户端的状态处理器，错误状态在这里按有界错误体抛出。
     */
    private byte[] send(HttpMethod method, URI uri, Object request, HttpHeaders headers) {
        RestClient.RequestBodySpec spec = client.method(method)
                .uri(uri)
                .headers(target -> target.putAll(headers));
        if (request != null) {
            spec.body(request);
        }
        return spec.exchange((httpRequest, httpResponse) -> {
            if (httpResponse.getStatusCode().isError()) {
                BoundedErrorResponses.throwFor(httpRequest, httpResponse);
            }
            return com.chaos.core.io.BoundedStreams.read(httpResponse.getBody(), maxResponseBytes,
                    () -> new IllegalStateException("服务响应超过上限"));
        });
    }

    /**
     * 设置哪些目标可以收到从当前请求上下文隐式透传的身份请求头（{@code X-User-Id}、{@code X-Tenant-Id}）。
     *
     * <p>默认只发给服务发现形式的地址，见 {@link IdentityHeaderTargets}；调用方显式传入的 {@code tenant}、
     * {@code operator} 不受影响。</p>
     *
     * @param identityHeaderTargets 目标规则，为 {@code null} 时恢复默认
     * @since 4.4.0
     */
    protected final void setIdentityHeaderTargets(IdentityHeaderTargets identityHeaderTargets) {
        this.identityHeaderTargets =
                identityHeaderTargets == null ? IdentityHeaderTargets.defaults() : identityHeaderTargets;
    }

    private URI resolve(String path) {
        return ServiceHttpAddress.resolve(baseUrl, path);
    }

    private URI resolve(String path, Map<String, String> query) {
        URI uri = resolve(path);
        if (query == null || query.isEmpty()) {
            return uri;
        }
        var builder = new StringBuilder(uri.toString()).append('?');
        boolean first = true;
        for (var entry : query.entrySet()) {
            if (!first) {
                builder.append('&');
            }
            first = false;
            builder.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8))
                    .append('=')
                    .append(URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8));
        }
        return URI.create(builder.toString());
    }

    /**
     * 添加调用方身份头；当 {@code tenant} 或 {@code operator} 非空白时分别写入
     * {@link ChaosHeaders#TENANT_ID}（{@code X-Tenant-Id}）与 {@link ChaosHeaders#USER_ID}（{@code X-User-Id}），
     * 子类可按自身协议覆盖。
     *
     * @param headers 即将发送的请求头
     * @param tenant 资源实际归属租户
     * @param operator 操作人或系统身份
     */
    protected void addIdentityHeaders(HttpHeaders headers, String tenant, String operator) {
        if (headers == null) {
            return;
        }
        if (tenant != null && !tenant.isBlank()) {
            headers.set(ChaosHeaders.TENANT_ID, tenant.trim());
        }
        if (operator != null && !operator.isBlank()) {
            headers.set(ChaosHeaders.USER_ID, operator.trim());
        }
    }

    /**
     * 调用方身份，供子类生成身份头或错误文案。
     *
     * @return 构造时传入的调用方名称
     */
    protected String caller() {
        return caller;
    }

    /**
     * 让单个 JSON 字符串上限与响应字节上限一致。Jackson 3 的流工厂不可变，只能基于调用方映射器的配置
     * 重建一个使用新流工厂的映射器；调用方实例保持不变。
     */
    private static ObjectMapper withMaxStringLength(ObjectMapper json, int maxStringLength) {
        TokenStreamFactory factory = json.tokenStreamFactory();
        if (!(factory instanceof JsonFactory jsonFactory) || !(json instanceof JsonMapper jsonMapper)) {
            return json;
        }
        StreamReadConstraints constraints = jsonFactory.streamReadConstraints().rebuild()
                .maxStringLength(maxStringLength)
                .build();
        JsonFactory limited = jsonFactory.rebuild().streamReadConstraints(constraints).build();
        return new FactoryReplacingBuilder(jsonMapper, limited).build();
    }

    /**
     * 保留原映射器全部配置与模块、只替换流工厂的构建器（{@code MapperBuilder} 没有公开的流工厂替换方法）。
     */
    private static final class FactoryReplacingBuilder extends JsonMapper.Builder {

        private FactoryReplacingBuilder(JsonMapper source, JsonFactory factory) {
            super(new JsonMapper.Builder.StateImpl(source.rebuild()));
            this._streamFactory = factory;
        }
    }
}
