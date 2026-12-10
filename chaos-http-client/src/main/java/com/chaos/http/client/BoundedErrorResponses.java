package com.chaos.http.client;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.UnknownHttpStatusCodeException;

/**
 * 把 4xx/5xx 响应转换为 Spring 标准 {@code HttpStatusCodeException}，但错误体最多读取
 * {@value #MAX_ERROR_BODY_BYTES} 字节，超出部分丢弃；状态码、响应头与异常类型与 Spring 默认处理一致。
 *
 * @author Michael
 * @since 4.0.0
 */
final class BoundedErrorResponses {

    static final int MAX_ERROR_BODY_BYTES = 64 * 1024;

    private BoundedErrorResponses() {
    }

    /**
     * 作为 {@code RestClient} 状态处理器使用：总是抛出与状态码对应的异常。
     *
     * @param request 原始请求
     * @param response 错误响应
     * @throws IOException 读取状态行失败
     */
    static void throwFor(HttpRequest request, ClientHttpResponse response) throws IOException {
        HttpStatusCode status = response.getStatusCode();
        String statusText = response.getStatusText();
        HttpHeaders headers = response.getHeaders();
        byte[] body = readBody(response);
        MediaType contentType = headers.getContentType();
        Charset charset = contentType != null ? contentType.getCharset() : null;
        String message = status.value() + " " + statusText + " on " + request.getMethod()
                + " request for \"" + request.getURI() + "\"";
        if (status.is4xxClientError()) {
            throw HttpClientErrorException.create(message, status, statusText, headers, body, charset);
        }
        if (status.is5xxServerError()) {
            throw HttpServerErrorException.create(message, status, statusText, headers, body, charset);
        }
        throw new UnknownHttpStatusCodeException(message, status.value(), statusText, headers, body, charset);
    }

    private static byte[] readBody(ClientHttpResponse response) {
        try (InputStream body = response.getBody()) {
            return body == null ? new byte[0] : body.readNBytes(MAX_ERROR_BODY_BYTES);
        } catch (IOException ex) {
            return new byte[0];
        }
    }
}
