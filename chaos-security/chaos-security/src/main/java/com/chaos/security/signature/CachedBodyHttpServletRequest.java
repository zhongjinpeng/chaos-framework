package com.chaos.security.signature;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;

/**
 * 请求体已被完整读入内存的请求包装，可重复读取。
 *
 * <p>原始请求的输入流被读走后，Servlet 容器不会再从请求体解析表单参数（Tomcat 在 {@code getInputStream()}
 * 之后直接跳过）。因此对 {@code application/x-www-form-urlencoded} 请求，本包装自行解析缓存的请求体，
 * 与查询串参数合并后提供 {@code getParameter*}，保证签名后的表单接口仍能读到 {@code @RequestParam}。
 * PUT/PATCH/DELETE 表单的请求体参数由 Spring 的 {@code FormContentFilter} 从缓存字节解析，本包装不重复合并。</p>
 *
 * @author Michael
 * @since 2.0.1
 */
final class CachedBodyHttpServletRequest extends HttpServletRequestWrapper {

    private final byte[] body;

    private volatile Map<String, String[]> parameters;

    CachedBodyHttpServletRequest(HttpServletRequest request, byte[] body) {
        super(request);
        this.body = body;
    }

    byte[] body() {
        return body;
    }

    @Override
    public ServletInputStream getInputStream() {
        ByteArrayInputStream input = new ByteArrayInputStream(body);
        return new ServletInputStream() {
            @Override
            public boolean isFinished() {
                return input.available() == 0;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener(ReadListener listener) {
                throw new UnsupportedOperationException("async read is not supported for signed requests");
            }

            @Override
            public int read() {
                return input.read();
            }

            @Override
            public int read(byte[] buffer, int offset, int length) {
                return input.read(buffer, offset, length);
            }
        };
    }

    @Override
    public BufferedReader getReader() {
        return new BufferedReader(new InputStreamReader(getInputStream(), charset()));
    }

    @Override
    public int getContentLength() {
        return body.length;
    }

    @Override
    public long getContentLengthLong() {
        return body.length;
    }

    @Override
    public String getParameter(String name) {
        String[] values = parameterMap().get(name);
        return values == null || values.length == 0 ? null : values[0];
    }

    @Override
    public Map<String, String[]> getParameterMap() {
        return parameterMap();
    }

    @Override
    public Enumeration<String> getParameterNames() {
        return Collections.enumeration(parameterMap().keySet());
    }

    @Override
    public String[] getParameterValues(String name) {
        String[] values = parameterMap().get(name);
        return values == null ? null : values.clone();
    }

    private Map<String, String[]> parameterMap() {
        Map<String, String[]> current = parameters;
        if (current == null) {
            current = buildParameters();
            parameters = current;
        }
        return current;
    }

    private Map<String, String[]> buildParameters() {
        // 输入流已被读走，容器返回的参数只含查询串。
        Map<String, List<String>> merged = new LinkedHashMap<>();
        super.getParameterMap().forEach((name, values) -> merged.computeIfAbsent(name, key -> new ArrayList<>())
                .addAll(List.of(values)));
        // 只有 POST 由本包装解析请求体（与 Tomcat parseBodyMethods=POST 一致）；PUT/PATCH/DELETE 表单交给外层
        // FormContentFilter 解析，否则它在带查询串时会把请求体参数再合并一次，同一参数出现两份。
        if ("POST".equalsIgnoreCase(getMethod()) && isFormUrlEncoded() && body.length > 0) {
            Charset charset = charset();
            for (String pair : new String(body, charset).split("&")) {
                if (pair.isEmpty()) {
                    continue;
                }
                int separator = pair.indexOf('=');
                try {
                    String name = URLDecoder.decode(separator < 0 ? pair : pair.substring(0, separator), charset);
                    String value = separator < 0 ? "" : URLDecoder.decode(pair.substring(separator + 1), charset);
                    merged.computeIfAbsent(name, key -> new ArrayList<>()).add(value);
                } catch (IllegalArgumentException ignored) {
                    // 非法百分号编码的参数直接忽略，与容器行为一致。
                }
            }
        }
        Map<String, String[]> result = new LinkedHashMap<>();
        merged.forEach((name, values) -> result.put(name, values.toArray(String[]::new)));
        return Collections.unmodifiableMap(result);
    }

    private boolean isFormUrlEncoded() {
        String contentType = getContentType();
        if (contentType == null || contentType.isBlank()) {
            return false;
        }
        try {
            return MediaType.APPLICATION_FORM_URLENCODED.includes(MediaType.parseMediaType(contentType));
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private Charset charset() {
        String encoding = getCharacterEncoding();
        if (encoding != null && !encoding.isBlank()) {
            try {
                return Charset.forName(encoding);
            } catch (RuntimeException ignored) {
                return StandardCharsets.UTF_8;
            }
        }
        return StandardCharsets.UTF_8;
    }
}
