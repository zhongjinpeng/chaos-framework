package com.chaos.web.reactive.ratelimit;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.http.codec.HttpMessageReader;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.reactive.function.server.HandlerStrategies;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.RouterFunctions;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.support.RouterFunctionMapping;
import org.springframework.web.reactive.result.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.util.pattern.PathPattern;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * 解析限流路由标识，与路径变量无关：
 * <ol>
 *     <li>注解控制器：命中的处理方法记为 {@code 类名#方法名}，与 Servlet 栈的限流 key 维度一致；</li>
 *     <li>函数式路由：命中的路径模式记为 {@code fn:<方法> <模式>}（如 {@code fn:GET /orders/{id}}）；</li>
 *     <li>都未命中（404、静态资源等）：按路径模板记为 {@code path:<方法> <模板>}，数字、UUID、长十六进制等
 *     形似 ID 的段归一为 {@code {id}}，只保留前 {@value #MAX_TEMPLATE_SEGMENTS} 段，避免随机路径产生无限多的计数 key。</li>
 * </ol>
 *
 * <p>只做映射查找，不执行 CORS 处理与处理器调用。映射列表在首次使用时解析并缓存。</p>
 *
 * @author Michael
 * @since 2.0.1
 */
public class HandlerMethodRateLimitRouteResolver implements ReactiveRateLimitRouteResolver {

    static final int MAX_TEMPLATE_SEGMENTS = 3;

    private static final Pattern ID_SEGMENT = Pattern.compile(
            "\\d+|[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}|[0-9a-fA-F]{16,}");

    private static final int MAX_SEGMENT_LENGTH = 32;

    /**
     * 路由谓词只匹配请求行与请求头，不读取请求体；消息读取器只用于构造 {@link ServerRequest}。
     */
    private static final List<HttpMessageReader<?>> MESSAGE_READERS =
            HandlerStrategies.withDefaults().messageReaders();

    private static final String HANDLER_ATTRIBUTE =
            HandlerMethodRateLimitRouteResolver.class.getName() + ".handlerMethod";

    private final Supplier<List<RequestMappingHandlerMapping>> mappingsSupplier;

    private final Supplier<List<RouterFunctionMapping>> routerMappingsSupplier;

    private volatile List<RequestMappingHandlerMapping> mappings;

    private volatile List<RouterFunctionMapping> routerMappings;

    /**
     * 创建只解析注解控制器的解析器。
     *
     * @param mappings 注解控制器映射提供者，首次使用时获取并缓存
     */
    public HandlerMethodRateLimitRouteResolver(Supplier<List<RequestMappingHandlerMapping>> mappings) {
        this(mappings, List::of);
    }

    /**
     * 创建解析器。
     *
     * @param mappings 注解控制器映射提供者，首次使用时获取并缓存
     * @param routerMappings 函数式路由映射提供者，首次使用时获取并缓存
     */
    public HandlerMethodRateLimitRouteResolver(Supplier<List<RequestMappingHandlerMapping>> mappings,
            Supplier<List<RouterFunctionMapping>> routerMappings) {
        this.mappingsSupplier = Objects.requireNonNull(mappings, "mappings must not be null");
        this.routerMappingsSupplier = routerMappings == null ? List::of : routerMappings;
    }

    @Override
    public Mono<HandlerMethod> resolveHandlerMethod(ServerWebExchange exchange) {
        Object cached = exchange.getAttribute(HANDLER_ATTRIBUTE);
        if (cached instanceof HandlerMethod handlerMethod) {
            return Mono.just(handlerMethod);
        }
        if (cached != null) {
            return Mono.empty();
        }
        // 结果（包括“没有匹配”）缓存在 exchange 上，限流过滤器先取注解、再取路由标识时只匹配一次。
        return Flux.fromIterable(mappings())
                .concatMap(mapping -> mapping.getHandlerInternal(exchange).onErrorResume(ex -> Mono.empty()))
                .next()
                .doOnNext(handlerMethod -> exchange.getAttributes().put(HANDLER_ATTRIBUTE, handlerMethod))
                .switchIfEmpty(Mono.defer(() -> {
                    exchange.getAttributes().put(HANDLER_ATTRIBUTE, Boolean.FALSE);
                    return Mono.empty();
                }));
    }

    @Override
    public Mono<String> resolve(ServerWebExchange exchange) {
        return resolveHandlerMethod(exchange)
                .map(HandlerMethodRateLimitRouteResolver::routeOf)
                .switchIfEmpty(Mono.defer(() -> functionalRoute(exchange)))
                .switchIfEmpty(Mono.fromSupplier(() -> pathTemplate(exchange)));
    }

    private List<RequestMappingHandlerMapping> mappings() {
        List<RequestMappingHandlerMapping> current = mappings;
        if (current == null) {
            current = resolveList(mappingsSupplier.get());
            if (!current.isEmpty()) {
                mappings = current;
            }
        }
        return current;
    }

    private List<RouterFunctionMapping> routerMappings() {
        List<RouterFunctionMapping> current = routerMappings;
        if (current == null) {
            current = resolveList(routerMappingsSupplier.get());
            if (!current.isEmpty()) {
                routerMappings = current;
            }
        }
        return current;
    }

    private static <T> List<T> resolveList(List<T> list) {
        return list == null ? List.of() : List.copyOf(list);
    }

    /**
     * 只做路由谓词匹配，不调用处理函数；路径谓词匹配时把模式写入 {@link RouterFunctions#MATCHING_PATTERN_ATTRIBUTE}。
     */
    private Mono<String> functionalRoute(ServerWebExchange exchange) {
        return Flux.fromIterable(routerMappings())
                .filter(mapping -> mapping.getRouterFunction() != null)
                .concatMap(mapping -> {
                    RouterFunction<?> routerFunction = mapping.getRouterFunction();
                    // 路径谓词会把模式与路径变量写入（并与已有值合并）exchange 属性；匹配完恢复原值，
                    // 否则 DispatcherHandler 正式路由时会与这里留下的模式合并，得到错误的 best-matching pattern
                    Map<String, Object> attributes = exchange.getAttributes();
                    Object previousPattern = attributes.get(RouterFunctions.MATCHING_PATTERN_ATTRIBUTE);
                    Object previousVariables = attributes.get(RouterFunctions.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
                    ServerRequest request = ServerRequest.create(exchange, MESSAGE_READERS);
                    return routerFunction.route(request)
                            .map(handler -> {
                                Object pattern = attributes.get(RouterFunctions.MATCHING_PATTERN_ATTRIBUTE);
                                String text = pattern instanceof PathPattern pathPattern
                                        ? pathPattern.getPatternString()
                                        : templateOf(exchange);
                                return "fn:" + exchange.getRequest().getMethod().name() + " " + text;
                            })
                            .onErrorResume(ex -> Mono.empty())
                            .doFinally(signal -> {
                                restore(attributes, RouterFunctions.MATCHING_PATTERN_ATTRIBUTE, previousPattern);
                                restore(attributes, RouterFunctions.URI_TEMPLATE_VARIABLES_ATTRIBUTE,
                                        previousVariables);
                            });
                })
                .next();
    }

    private static void restore(Map<String, Object> attributes, String name, Object previous) {
        if (previous == null) {
            attributes.remove(name);
        } else {
            attributes.put(name, previous);
        }
    }

    private static String pathTemplate(ServerWebExchange exchange) {
        return "path:" + exchange.getRequest().getMethod().name() + " " + templateOf(exchange);
    }

    static String templateOf(ServerWebExchange exchange) {
        String path = exchange.getRequest().getPath().pathWithinApplication().value();
        String[] segments = path.split("/");
        StringBuilder template = new StringBuilder();
        int kept = 0;
        for (String segment : segments) {
            if (segment.isEmpty()) {
                continue;
            }
            if (kept == MAX_TEMPLATE_SEGMENTS) {
                template.append("/**");
                break;
            }
            template.append('/');
            if (segment.length() > MAX_SEGMENT_LENGTH || ID_SEGMENT.matcher(segment).matches()) {
                template.append("{id}");
            } else {
                template.append(segment.toLowerCase(Locale.ROOT));
            }
            kept++;
        }
        return template.isEmpty() ? "/" : template.toString();
    }

    private static String routeOf(HandlerMethod handlerMethod) {
        return handlerMethod.getBeanType().getName() + "#" + handlerMethod.getMethod().getName();
    }
}
