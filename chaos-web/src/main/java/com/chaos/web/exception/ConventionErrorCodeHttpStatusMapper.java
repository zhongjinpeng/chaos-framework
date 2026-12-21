package com.chaos.web.exception;

import com.chaos.core.exception.ErrorCodeConventions;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.springframework.http.HttpStatus;

/**
 * 按错误码后缀约定及可选精确/后缀覆写规则映射 HTTP 状态。
 *
 * <p>只处理调用方指定的业务错误码范围；命中范围后依次按以下优先级解析：</p>
 * <ol>
 *     <li>精确错误码覆写（{@code exactStatuses}）；</li>
 *     <li>自定义后缀覆写（{@code suffixStatuses}，按后缀长度降序匹配以保证更具体的后缀优先）；</li>
 *     <li>框架内置后缀约定（{@link ErrorCodeConventions#statusBySuffix(String)}：{@code _NOT_FOUND} → 404、
 *     {@code _FORBIDDEN} → 403、重复与并发冲突 → 409、认证失败 → 401、限流 → 429、依赖不可用或超时 → 503）；</li>
 *     <li>默认业务拒绝状态（默认 400 {@link HttpStatus#BAD_REQUEST}）。</li>
 * </ol>
 *
 * <p>返回 {@code null} 时由框架默认映射处理。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ConventionErrorCodeHttpStatusMapper implements ErrorCodeHttpStatusMapper {

    private final Predicate<String> applies;

    private final Map<String, HttpStatus> exactStatuses;

    private final List<Map.Entry<String, HttpStatus>> suffixStatuses;

    private final HttpStatus defaultStatus;

    /**
     * 创建约定映射器。
     *
     * @param applies 判断错误码是否属于本服务的业务码
     */
    public ConventionErrorCodeHttpStatusMapper(Predicate<String> applies) {
        this(applies, Map.of(), Map.of(), HttpStatus.BAD_REQUEST);
    }

    /**
     * 创建带精确与后缀覆写的约定映射器。
     *
     * @param applies 判断错误码是否属于本服务的业务码
     * @param exactStatuses 精确错误码到 HTTP 状态的覆写映射（最高优先级），可为空
     * @param suffixStatuses 自定义错误码后缀到 HTTP 状态的覆写映射（优先于内置后缀约定），可为空
     * @param defaultStatus 命中业务范围但未匹配任何规则时的默认状态，为空时取 400
     * @since 4.3.0
     */
    public ConventionErrorCodeHttpStatusMapper(
            Predicate<String> applies,
            Map<String, HttpStatus> exactStatuses,
            Map<String, HttpStatus> suffixStatuses,
            HttpStatus defaultStatus) {
        this.applies = applies;
        this.exactStatuses = sanitizeMap(exactStatuses);
        this.suffixStatuses = sanitizeMap(suffixStatuses).entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, HttpStatus>>comparingInt(entry -> entry.getKey().length())
                        .reversed())
                .toList();
        this.defaultStatus = defaultStatus == null ? HttpStatus.BAD_REQUEST : defaultStatus;
    }

    /**
     * 创建基于错误码前缀集合的约定映射器。
     *
     * @param prefixes 归属本服务的业务错误码前缀集合（如 {@code COMMON_}、{@code REPORT_}）
     * @param exactStatuses 精确错误码到 HTTP 状态的覆写映射，可为空
     * @param suffixStatuses 自定义错误码后缀到 HTTP 状态的覆写映射，可为空
     * @param defaultStatus 命中前缀但未匹配任何规则时的默认状态，为空时取 400
     * @since 4.3.0
     */
    public ConventionErrorCodeHttpStatusMapper(
            Set<String> prefixes,
            Map<String, HttpStatus> exactStatuses,
            Map<String, HttpStatus> suffixStatuses,
            HttpStatus defaultStatus) {
        this(prefixPredicate(prefixes), exactStatuses, suffixStatuses, defaultStatus);
    }

    @Override
    public HttpStatus resolve(String code) {
        if (code == null || applies == null || !applies.test(code)) {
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

    private static Predicate<String> prefixPredicate(Set<String> prefixes) {
        if (prefixes == null || prefixes.isEmpty()) {
            return code -> false;
        }
        List<String> validPrefixes = prefixes.stream()
                .filter(prefix -> prefix != null && !prefix.isBlank())
                .toList();
        if (validPrefixes.isEmpty()) {
            return code -> false;
        }
        return code -> validPrefixes.stream().anyMatch(code::startsWith);
    }

    private static Map<String, HttpStatus> sanitizeMap(Map<String, HttpStatus> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Map<String, HttpStatus> cleaned = new LinkedHashMap<>();
        source.forEach((key, value) -> {
            if (key != null && !key.isBlank() && value != null) {
                cleaned.put(key.trim(), value);
            }
        });
        return Map.copyOf(cleaned);
    }
}
