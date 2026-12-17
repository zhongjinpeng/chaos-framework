package com.chaos.http.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpResponse;

/**
 * {@link BoundedClientHttpResponseInterceptor} 单元测试。
 */
class BoundedClientHttpResponseInterceptorTest {

    @Test
    void shouldRejectNonPositiveLimit() {
        assertThatThrownBy(() -> new BoundedClientHttpResponseInterceptor(0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BoundedClientHttpResponseInterceptor(-10))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldPassThroughResponseWithinLimit() throws IOException {
        BoundedClientHttpResponseInterceptor interceptor = new BoundedClientHttpResponseInterceptor(16);
        AtomicBoolean closed = new AtomicBoolean();
        StubResponse delegate = new StubResponse("hello-chaos".getBytes(StandardCharsets.UTF_8), closed);

        ClientHttpResponse response = interceptor.intercept(stubRequest(), new byte[0], (req, body) -> delegate);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().readAllBytes()).isEqualTo("hello-chaos".getBytes(StandardCharsets.UTF_8));
        response.close();
        assertThat(closed).isTrue();
    }

    @Test
    void shouldRejectResponseExceedingLimitAndCloseDelegate() {
        BoundedClientHttpResponseInterceptor interceptor = new BoundedClientHttpResponseInterceptor(8);
        AtomicBoolean closed = new AtomicBoolean();
        StubResponse delegate = new StubResponse("0123456789".getBytes(StandardCharsets.UTF_8), closed);

        assertThatThrownBy(() -> interceptor.intercept(stubRequest(), new byte[0], (req, body) -> delegate))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("超过上限");
        assertThat(closed).isTrue();
    }

    private static HttpRequest stubRequest() {
        return new HttpRequest() {
            @Override
            public HttpMethod getMethod() {
                return HttpMethod.GET;
            }

            @Override
            public URI getURI() {
                return URI.create("http://127.0.0.1/internal/demo");
            }

            @Override
            public java.util.Map<String, Object> getAttributes() {
                return java.util.Map.of();
            }

            @Override
            public HttpHeaders getHeaders() {
                return new HttpHeaders();
            }
        };
    }

    private static final class StubResponse implements ClientHttpResponse {

        private final byte[] payload;

        private final AtomicBoolean closed;

        private StubResponse(byte[] payload, AtomicBoolean closed) {
            this.payload = payload;
            this.closed = closed;
        }

        @Override
        public HttpStatusCode getStatusCode() {
            return HttpStatus.OK;
        }

        @Override
        public String getStatusText() {
            return "OK";
        }

        @Override
        public void close() {
            closed.set(true);
        }

        @Override
        public InputStream getBody() {
            return new ByteArrayInputStream(payload);
        }

        @Override
        public HttpHeaders getHeaders() {
            return new HttpHeaders();
        }
    }
}
