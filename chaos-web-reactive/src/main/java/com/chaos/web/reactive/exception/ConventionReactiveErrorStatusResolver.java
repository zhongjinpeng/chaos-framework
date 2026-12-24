package com.chaos.web.reactive.exception;

import com.chaos.core.exception.ErrorCodeConventions;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.springframework.http.HttpStatus;

/**
 * 按 {@code chaos.web.error-status.*} 把业务错误码映射为 HTTP 状态码的响应式实现。
 *
 * <p>规则与 Servlet 栈的 {@code ConventionErrorCodeHttpStatusMapper} 一致，保证同一份配置在两种技术栈得到相同的状态码：
 * 错误码不以登记的前缀开头时返回 {@code null}（交给框架默认约定）；否则依次匹配精确覆写、自定义后缀覆写（长后缀优先）、
 * 内置后缀约定，都没命中时取默认状态码。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public class ConventionReactiveErrorStatusResolver implements Function<String, HttpStatus> {

    private final List<String> prefixes;

    private final Map<String, HttpStatus> exactStatuses;

    private final List<Map.Entry<String, HttpStatus>> suffixStatuses;

    private final HttpStatus defaultStatus;

    /**
     * 创建映射器。
     *
     * @param prefixes 归属本服务的业务错误码前缀
     * @param exactStatuses 精确错误码到 HTTP 状态码（400-599）的覆写
     * @param suffixStatuses 错误码后缀到 HTTP 状态码（400-599）的覆写
     * @param defaultStatus 命中前缀但没有匹配规则时的状态码
     * @throws IllegalArgumentException 状态码不是 400-599 之间的合法 HTTP 状态码
     */
    public ConventionReactiveErrorStatusResolver(
            Collection<String> prefixes,
            Map<String, Integer> exactStatuses,
            Map<String, Integer> suffixStatuses,
            int defaultStatus) {
        this.prefixes = prefixes == null ? List.of()
                : prefixes.stream().filter(prefix -> prefix != null && !prefix.isBlank()).toList();
        this.exactStatuses = Map.copyOf(resolve("exact-statuses", exactStatuses));
        this.suffixStatuses = resolve("suffix-statuses", suffixStatuses).entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, HttpStatus>>comparingInt(entry -> entry.getKey().length())
                        .reversed())
                .toList();
        this.defaultStatus = status("default-status", defaultStatus);
    }

    @Override
    public HttpStatus apply(String code) {
        if (code == null || prefixes.stream().noneMatch(code::startsWith)) {
            return null;
        }
        HttpStatus exact = exactStatuses.get(code);
        if (exact != null) {
            return exact;
        }
        for (Map.Entry<String, HttpStatus> entry : suffixStatuses) {
            if (code.endsWith(entry.getKey())) {
                return entry.getValue();
            }
        }
        int status = ErrorCodeConventions.statusBySuffix(code);
        HttpStatus resolved = status == 0 ? null : HttpStatus.resolve(status);
        return resolved == null ? defaultStatus : resolved;
    }

    private static Map<String, HttpStatus> resolve(String property, Map<String, Integer> raw) {
        Map<String, HttpStatus> resolved = new LinkedHashMap<>();
        if (raw != null) {
            raw.forEach((key, value) -> {
                if (key != null && !key.isBlank() && value != null) {
                    resolved.put(key.trim(), status(property + "." + key, value));
                }
            });
        }
        return resolved;
    }

    private static HttpStatus status(String property, int value) {
        HttpStatus status = HttpStatus.resolve(value);
        if (status == null || value < 400 || value > 599) {
            throw new IllegalArgumentException(
                    "chaos.web.error-status." + property + " 必须是 400-599 之间的 HTTP 状态码: " + value);
        }
        return status;
    }
}
