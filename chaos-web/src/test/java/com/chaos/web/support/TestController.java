package com.chaos.web.support;

import com.chaos.core.exception.BizException;
import com.chaos.core.exception.ChaosException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.web.idempotent.Idempotent;
import com.chaos.web.ratelimit.RateLimit;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.DeferredResult;
import org.springframework.web.server.ResponseStatusException;

/**
 * Web 层 MockMvc 测试用控制器。
 */
@RestController
public class TestController {

    public final AtomicInteger created = new AtomicInteger();

    @Idempotent
    @PostMapping("/orders")
    public Map<String, Object> create(@RequestParam(defaultValue = "false") boolean fail) {
        if (fail) {
            throw new BizException(CommonErrorCode.BAD_REQUEST, "invalid order");
        }
        return Map.of("id", created.incrementAndGet());
    }

    @Idempotent
    @PostMapping(path = "/orders/json", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> createJson(@RequestBody Map<String, Object> body) {
        return Map.of("id", created.incrementAndGet(), "item", String.valueOf(body.get("item")));
    }

    @Idempotent
    @PostMapping("/orders/async-future")
    public CompletableFuture<Map<String, Object>> createAsyncFuture() {
        return CompletableFuture.completedFuture(Map.of("id", created.incrementAndGet(), "mode", "future"));
    }

    @Idempotent
    @PostMapping("/orders/async-deferred")
    public DeferredResult<Map<String, Object>> createAsyncDeferred() {
        DeferredResult<Map<String, Object>> deferred = new DeferredResult<>();
        deferred.setResult(Map.of("id", created.incrementAndGet(), "mode", "deferred"));
        return deferred;
    }

    @Idempotent
    @PostMapping("/orders/multi-headers")
    public ResponseEntity<Map<String, Object>> createWithMultiHeaders() {
        int id = created.incrementAndGet();
        HttpHeaders headers = new HttpHeaders();
        headers.setLocation(URI.create("/orders/" + id));
        headers.add("X-Multi-Tag", "alpha");
        headers.add("X-Multi-Tag", "beta");
        return new ResponseEntity<>(Map.of("id", id), headers, HttpStatus.CREATED);
    }

    @Idempotent
    @PostMapping("/orders/export-stream")
    public void exportBinaryStream(HttpServletResponse response) throws IOException {
        created.incrementAndGet();
        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.getOutputStream().write("xlsx-binary-payload-bytes".getBytes(StandardCharsets.UTF_8));
    }

    @Idempotent(requireKey = false)
    @PostMapping("/orders/optional-key")
    public Map<String, Object> optionalKey() {
        return Map.of("id", created.incrementAndGet());
    }

    /**
     * 201 + Location 的创建类接口：回放必须连状态码和 Location 一起还原。
     */
    @Idempotent
    @PostMapping("/orders/created")
    public ResponseEntity<Map<String, Object>> createdWithLocation() {
        int id = created.incrementAndGet();
        return ResponseEntity.created(URI.create("/orders/" + id)).body(Map.of("id", id));
    }

    /**
     * 关闭回放的幂等接口：重复请求仍然返回 409。
     */
    @Idempotent(replay = false)
    @PostMapping("/orders/no-replay")
    public Map<String, Object> noReplay() {
        return Map.of("id", created.incrementAndGet());
    }

    @RateLimit(permitsPerSecond = 1)
    @GetMapping("/limited")
    public String limited() {
        return "ok";
    }

    @RateLimit(permitsPerSecond = 1)
    @GetMapping("/limited-async")
    public CompletableFuture<String> limitedAsync() {
        return CompletableFuture.completedFuture("ok");
    }

    @RateLimit(permits = 2, window = "1m")
    @GetMapping("/limited-window")
    public String limitedByWindow() {
        return "ok";
    }

    @RateLimit(permitsPerSecond = 1, onError = com.chaos.core.ratelimit.RateLimitFailurePolicy.ALLOW)
    @GetMapping("/limited-allow-on-error")
    public String limitedAllowOnError() {
        return "ok";
    }

    @RateLimit(permitsPerSecond = 1, onError = com.chaos.core.ratelimit.RateLimitFailurePolicy.REJECT)
    @GetMapping("/limited-reject-on-error")
    public String limitedRejectOnError() {
        return "ok";
    }

    @RateLimit(permitsPerSecond = 1, dimension = RateLimit.Dimension.TENANT)
    @GetMapping("/limited-tenant")
    public String limitedByTenant() {
        return "ok";
    }

    @GetMapping("/string-entity")
    public ResponseEntity<String> stringEntity() {
        return ResponseEntity.ok("plain");
    }

    @GetMapping("/object-string")
    public Object objectString() {
        return "plain-object";
    }

    @GetMapping("/map")
    public Map<String, Object> map() {
        return Map.of("date", "2026-01-02", "count", 1);
    }

    @GetMapping("/status")
    public String status() {
        throw new ResponseStatusException(HttpStatus.GONE, "resource gone with secret detail");
    }

    @GetMapping("/server-error")
    public String serverError() {
        throw new ChaosException(CommonErrorCode.INTERNAL_ERROR, "jdbc:mysql://10.0.0.1 password=secret");
    }

    @GetMapping("/biz-too-many-requests")
    public String bizTooManyRequests() {
        throw new BizException(CommonErrorCode.TOO_MANY_REQUESTS);
    }

    @GetMapping("/header")
    public String header(@RequestHeader("X-Required") String required) {
        return required;
    }

    /**
     * 可预期的参数拒绝：应返回 400 而不是 500。
     */
    @GetMapping("/invalid-argument")
    public String invalidArgument() {
        throw new IllegalArgumentException("quantities must be positive");
    }

    @GetMapping("/boom")
    public String boom() {
        throw new IllegalStateException("boom");
    }
}
