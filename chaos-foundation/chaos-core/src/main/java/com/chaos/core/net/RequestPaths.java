package com.chaos.core.net;

import java.util.Locale;

/**
 * 请求路径歧义判断的唯一实现，Servlet 与 WebFlux 两套技术栈共用。
 *
 * <p>排除路径、放行路径这类“命中就跳过保护”的判断，必须先确认路径没有歧义：
 * {@code /actuator/health/..;/../api/orders} 这类写法在不同组件里会被解析成不同的路径，可能命中排除规则而跳过
 * 认证、租户校验或限流。歧义路径一律按“不排除、不放行”处理，由后续过滤器照常保护。</p>
 *
 * <p>此前各过滤器各有一份拷贝，规则已经分叉（有的不查空段，有的不查 {@code .} 段）。本类取各拷贝的并集。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public final class RequestPaths {

    private static final String[] AMBIGUOUS_ENCODED_TOKENS = {"%2e", "%2f", "%5c", "%25", "%3b", "%00"};

    private RequestPaths() {
    }

    /**
     * 判断请求路径是否有歧义。
     *
     * @param rawPath 未解码的原始路径（Servlet {@code getRequestURI()}、WebFlux {@code getURI().getRawPath()}）
     * @param applicationPath 去掉 context-path 并解码后的应用内路径
     * @return 任一形式有歧义时返回 {@code true}
     */
    public static boolean isAmbiguous(String rawPath, String applicationPath) {
        return isAmbiguousRaw(rawPath) || isAmbiguousDecoded(applicationPath);
    }

    /**
     * 判断未解码的原始路径是否有歧义：为空、含矩阵参数分隔符 {@code ;}、反斜杠，
     * 或含编码后的点、斜杠、反斜杠、百分号（二次编码）、分号、NUL，或含 {@code .} / {@code ..} 段。
     *
     * @param rawPath 未解码的原始路径
     * @return 有歧义时返回 {@code true}
     */
    public static boolean isAmbiguousRaw(String rawPath) {
        if (rawPath == null || rawPath.indexOf(';') >= 0 || rawPath.indexOf('\\') >= 0) {
            return true;
        }
        String lower = rawPath.toLowerCase(Locale.ROOT);
        for (String token : AMBIGUOUS_ENCODED_TOKENS) {
            if (lower.contains(token)) {
                return true;
            }
        }
        return hasDotSegment(rawPath);
    }

    /**
     * 判断解码后的路径是否有歧义：为空、含空段（{@code //}）、{@code .} / {@code ..} 段、反斜杠或 {@code ;}。
     *
     * @param path 解码后的路径
     * @return 有歧义时返回 {@code true}
     */
    public static boolean isAmbiguousDecoded(String path) {
        if (path == null || path.isEmpty() || path.contains("//")
                || path.indexOf('\\') >= 0 || path.indexOf(';') >= 0) {
            return true;
        }
        return hasDotSegment(path);
    }

    /**
     * 路径中是否存在 {@code .} 或 {@code ..} 段。
     *
     * @param path 路径，可为 {@code null}
     * @return 存在时返回 {@code true}
     */
    public static boolean hasDotSegment(String path) {
        if (path == null) {
            return false;
        }
        for (String segment : path.split("/", -1)) {
            if (".".equals(segment) || "..".equals(segment)) {
                return true;
            }
        }
        return false;
    }
}
