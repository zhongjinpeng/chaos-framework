package com.chaos.security.api.signature;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * {@link ApiSignatureVerifier} 单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class ApiSignatureVerifierTest {

    private static final Instant NOW = Instant.parse("2026-12-05T08:00:00Z");

    private static final String SECRET = "s3cr3t-key";

    private final ApiSignatureVerifier verifier = new ApiSignatureVerifier(
            new StaticApiCredentialProvider(List.of(
                    new ApiCredential("partner-a", SECRET, "tenant-a", Set.of("order:read"), true),
                    new ApiCredential("partner-off", SECRET, null, Set.of(), false))),
            new InMemoryNonceStore(Clock.fixed(NOW, ZoneOffset.UTC), 100),
            Duration.ofMinutes(5),
            Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void shouldAcceptValidSignatureAndRejectReplay() {
        ApiSignatureVerifier.SignedRequest request = signed("partner-a", NOW.toEpochMilli(), "nonce-0001",
                "{\"orderNo\":\"A1\"}");

        ApiSignatureVerifier.Result first = verifier.verify(request);
        ApiSignatureVerifier.Result replay = verifier.verify(request);

        assertThat(first.passed()).isTrue();
        assertThat(first.credential().tenantId()).isEqualTo("tenant-a");
        assertThat(replay.errorCode()).isEqualTo(ApiSignatureErrorCode.API_SIGNATURE_REPLAYED_UNAUTHORIZED);
    }

    @Test
    void shouldRejectTamperedBody() {
        ApiSignatureVerifier.SignedRequest signed = signed("partner-a", NOW.toEpochMilli(), "nonce-0002", "{\"a\":1}");
        ApiSignatureVerifier.SignedRequest tampered = new ApiSignatureVerifier.SignedRequest(signed.method(),
                signed.path(), signed.rawQuery(), signed.appKey(), signed.timestamp(), signed.nonce(),
                signed.signature(), ApiSignatures.sha256Hex("{\"a\":2}".getBytes(StandardCharsets.UTF_8)));

        assertThat(verifier.verify(tampered).errorCode())
                .isEqualTo(ApiSignatureErrorCode.API_SIGNATURE_INVALID_UNAUTHORIZED);
    }

    @Test
    void shouldRejectExpiredTimestampAndDisabledCredential() {
        assertThat(verifier.verify(signed("partner-a", NOW.minus(Duration.ofMinutes(6)).toEpochMilli(),
                "nonce-0003", "")).errorCode()).isEqualTo(ApiSignatureErrorCode.API_SIGNATURE_EXPIRED_UNAUTHORIZED);
        assertThat(verifier.verify(signed("partner-off", NOW.toEpochMilli(), "nonce-0004", "")).errorCode())
                .isEqualTo(ApiSignatureErrorCode.API_SIGNATURE_INVALID_UNAUTHORIZED);
    }

    @Test
    void shouldRejectMissingOrMalformedHeaders() {
        ApiSignatureVerifier.SignedRequest noNonce = new ApiSignatureVerifier.SignedRequest("POST", "/open/orders",
                null, "partner-a", String.valueOf(NOW.toEpochMilli()), "short", "sig", ApiSignatures.EMPTY_BODY_SHA256);

        assertThat(verifier.verify(noNonce).errorCode())
                .isEqualTo(ApiSignatureErrorCode.API_SIGNATURE_MISSING_UNAUTHORIZED);
    }

    @Test
    void canonicalQueryShouldNotDependOnParameterOrderOrEncoding() {
        assertThat(ApiSignatures.canonicalQuery("b=x+y&a=2&a=1"))
                .isEqualTo(ApiSignatures.canonicalQuery("a=1&a=2&b=x%20y"))
                .isEqualTo("a=1&a=2&b=x%20y");
    }

    private static ApiSignatureVerifier.SignedRequest signed(String appKey, long timestamp, String nonce, String body) {
        String bodyHash = ApiSignatures.sha256Hex(body.getBytes(StandardCharsets.UTF_8));
        String canonical = ApiSignatures.canonicalString("POST", "/open/orders/create", "source=web", appKey,
                String.valueOf(timestamp), nonce, bodyHash);
        return new ApiSignatureVerifier.SignedRequest("POST", "/open/orders/create", "source=web", appKey,
                String.valueOf(timestamp), nonce, ApiSignatures.sign(SECRET, canonical), bodyHash);
    }

    @Test
    void malformedQueryIsDetectedWithoutThrowing() {
        assertThat(ApiSignatures.isWellFormedQuery(null)).isTrue();
        assertThat(ApiSignatures.isWellFormedQuery("a=1&b=x%20y")).isTrue();
        assertThat(ApiSignatures.isWellFormedQuery("a=%zz")).isFalse();
        assertThat(ApiSignatures.isWellFormedQuery("a=%2")).isFalse();
    }
}
