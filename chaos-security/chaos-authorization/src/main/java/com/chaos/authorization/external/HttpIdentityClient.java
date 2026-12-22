package com.chaos.authorization.external;

import com.nimbusds.jose.util.JSONObjectUtils;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.time.Duration;
import java.util.Map;
import org.springframework.security.authentication.AuthenticationServiceException;

/**
 * 访问外部身份源的 HTTP 客户端。异常信息不包含请求地址，地址参数中有凭证。
 *
 * @author Michael
 * @since 4.4.0
 */
final class HttpIdentityClient {

    private final HttpClient client;
    private final Duration readTimeout;

    HttpIdentityClient(Duration connectTimeout, Duration readTimeout) {
        this.client = HttpClient.newBuilder().connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER).build();
        this.readTimeout = readTimeout;
    }

    Response get(URI uri, Map<String, String> headers) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri).GET();
        headers.forEach(builder::header);
        return send(builder);
    }

    Response post(URI uri, Map<String, Object> body) {
        return send(HttpRequest.newBuilder(uri).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSONObjectUtils.toJSONString(body))));
    }

    static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private Response send(HttpRequest.Builder builder) {
        try {
            HttpResponse<String> response = client.send(builder.timeout(readTimeout)
                    .header("Accept", "application/json").build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 500 || response.statusCode() == 429) {
                throw new AuthenticationServiceException("identity provider returned HTTP " + response.statusCode());
            }
            return new Response(response.statusCode(), JSONObjectUtils.parse(response.body()));
        } catch (IOException e) {
            throw new AuthenticationServiceException("identity provider is unreachable: " + e.getClass().getSimpleName());
        } catch (ParseException e) {
            throw new AuthenticationServiceException("identity provider returned an invalid response");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AuthenticationServiceException("interrupted while calling the identity provider");
        }
    }

    record Response(int status, Map<String, Object> body) {

        String text(String name) {
            Object value = body.get(name);
            return value == null ? "" : value.toString();
        }
    }
}
