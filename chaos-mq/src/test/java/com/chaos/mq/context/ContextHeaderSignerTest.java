package com.chaos.mq.context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.MessageHeaders;
import com.chaos.mq.consumer.ContextHeaderTrustPolicy;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 上下文消息头签名与验签测试。
 */
class ContextHeaderSignerTest {

    private static final String SECRET = "0123456789abcdef0123456789abcdef-current";

    private static final String OLD_SECRET = "0123456789abcdef0123456789abcdef-previous";

    private final ContextHeaderSigner signer = new ContextHeaderSigner(SECRET, List.of());

    /**
     * 带租户 / 用户的消息签名后验签通过；没有租户也没有用户的消息不签名。
     */
    @Test
    void shouldSignAndVerifyContextHeaders() {
        MessageEnvelope<String> signed = signer.sign(envelope("m-1", "order.created", "tenant-a", "user-1"));

        assertThat(signed.headers().get(MessageHeaders.CONTEXT_SIGNATURE)).startsWith("v1.");
        assertThat(signer.verify(signed)).isEqualTo(ContextHeaderSigner.Verification.VALID);

        MessageEnvelope<String> anonymous = new MessageEnvelope<>("m-2", "order.created", "", "p", Map.of(), Instant.EPOCH);
        assertThat(signer.sign(anonymous)).isSameAs(anonymous);
        assertThat(signer.verify(anonymous)).isEqualTo(ContextHeaderSigner.Verification.MISSING);
    }

    /**
     * 租户、用户、topic、消息 ID 任何一项被改动，或签名格式不合法，验签都失败。
     */
    @Test
    void shouldRejectTamperedOrForgedSignature() {
        MessageEnvelope<String> signed = signer.sign(envelope("m-1", "order.created", "tenant-a", "user-1"));
        String signature = signed.headers().get(MessageHeaders.CONTEXT_SIGNATURE);

        assertThat(signer.verify(withSignature(envelope("m-1", "order.created", "tenant-b", "user-1"), signature)))
                .isEqualTo(ContextHeaderSigner.Verification.INVALID);
        assertThat(signer.verify(withSignature(envelope("m-1", "order.created", "tenant-a", "admin"), signature)))
                .isEqualTo(ContextHeaderSigner.Verification.INVALID);
        assertThat(signer.verify(withSignature(envelope("m-1", "refund.created", "tenant-a", "user-1"), signature)))
                .isEqualTo(ContextHeaderSigner.Verification.INVALID);
        assertThat(signer.verify(withSignature(envelope("m-9", "order.created", "tenant-a", "user-1"), signature)))
                .isEqualTo(ContextHeaderSigner.Verification.INVALID);
        // 字段带长度前缀：把租户与用户的边界挪动后拼接结果相同也不能通过
        assertThat(signer.verify(withSignature(envelope("m-1", "order.created", "tenant-", "auser-1"), signature)))
                .isEqualTo(ContextHeaderSigner.Verification.INVALID);
        for (String forged : List.of("v2." + signature.substring(3), "v1.***", "garbage", "v1.")) {
            assertThat(signer.verify(withSignature(envelope("m-1", "order.created", "tenant-a", "user-1"), forged)))
                    .as(forged)
                    .isEqualTo(ContextHeaderSigner.Verification.INVALID);
        }
        ContextHeaderSigner stranger = new ContextHeaderSigner("another-secret-another-secret-another", null);
        assertThat(stranger.verify(signed)).isEqualTo(ContextHeaderSigner.Verification.INVALID);
    }

    /**
     * 密钥轮换：新密钥签名，旧密钥签的在途消息仍可验签；已带签名的消息不会被重新背书。
     */
    @Test
    void shouldVerifyWithPreviousSecretsAndKeepExistingSignature() {
        MessageEnvelope<String> signedByOld = new ContextHeaderSigner(OLD_SECRET, null)
                .sign(envelope("m-1", "order.created", "tenant-a", "user-1"));
        ContextHeaderSigner rotated = new ContextHeaderSigner(SECRET, List.of(OLD_SECRET, " "));

        assertThat(rotated.verify(signedByOld)).isEqualTo(ContextHeaderSigner.Verification.VALID);
        assertThat(signer.verify(signedByOld)).isEqualTo(ContextHeaderSigner.Verification.INVALID);
        assertThat(rotated.sign(signedByOld)).isSameAs(signedByOld);

        MessageEnvelope<String> forged = withSignature(envelope("m-1", "order.created", "tenant-b", "user-1"), "v1.AAAA");
        assertThat(rotated.sign(forged)).isSameAs(forged);
        assertThat(rotated.verify(forged)).isEqualTo(ContextHeaderSigner.Verification.INVALID);
    }

    /**
     * 密钥为空或不足 32 字节时拒绝创建。
     */
    @Test
    void shouldRejectWeakSecret() {
        assertThatThrownBy(() -> new ContextHeaderSigner(" ", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ContextHeaderSigner("too-short", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("32");
        assertThatThrownBy(() -> new ContextHeaderSigner(SECRET, List.of("short")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 信任策略：签名有效即受信；签名无效时即使 topic 在白名单也不受信；无签名时回落到白名单；白名单为空即不信任。
     */
    @Test
    void trustPolicyShouldPreferSignatureOverTopicWhitelist() {
        MessageEnvelope<String> signed = signer.sign(envelope("m-1", "order.created", "tenant-a", "user-1"));
        MessageEnvelope<String> unsigned = envelope("m-2", "order.created", "tenant-a", "user-1");
        MessageEnvelope<String> forged = withSignature(envelope("m-3", "order.created", "tenant-b", "user-1"),
                signed.headers().get(MessageHeaders.CONTEXT_SIGNATURE));

        ContextHeaderTrustPolicy signatureOnly = ContextHeaderTrustPolicy.of(true, List.of(), signer);
        assertThat(signatureOnly.trusts(signed)).isTrue();
        assertThat(signatureOnly.trusts(unsigned)).isFalse();
        assertThat(signatureOnly.trusts(forged)).isFalse();

        ContextHeaderTrustPolicy withWhitelist = ContextHeaderTrustPolicy.of(true, List.of("order.*"), signer);
        assertThat(withWhitelist.trusts(unsigned)).isTrue();
        assertThat(withWhitelist.trusts(forged)).isFalse();

        ContextHeaderTrustPolicy whitelistOnly = ContextHeaderTrustPolicy.of(true, List.of("order.*"));
        assertThat(whitelistOnly.trusts(forged)).isTrue();
        assertThat(whitelistOnly.trusts(envelope("m-4", "external.callback", "tenant-a", "user-1"))).isFalse();

        assertThat(ContextHeaderTrustPolicy.of(true, List.of()).trusts(unsigned)).isFalse();
        assertThat(ContextHeaderTrustPolicy.of(false, List.of("*"), signer).trusts(signed)).isFalse();
        assertThat(ContextHeaderTrustPolicy.trustNone().trusts(signed)).isFalse();
        assertThat(ContextHeaderTrustPolicy.trustAll().trusts(unsigned)).isTrue();
    }

    private static MessageEnvelope<String> envelope(String messageId, String topic, String tenantId, String userId) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put(ChaosHeaders.TENANT_ID, tenantId);
        headers.put(ChaosHeaders.USER_ID, userId);
        return new MessageEnvelope<>(messageId, topic, "", "payload", headers, Instant.EPOCH);
    }

    private static MessageEnvelope<String> withSignature(MessageEnvelope<String> message, String signature) {
        Map<String, String> headers = new LinkedHashMap<>(message.headers());
        headers.put(MessageHeaders.CONTEXT_SIGNATURE, signature);
        return new MessageEnvelope<>(message.messageId(), message.topic(), message.tag(), message.payload(), headers,
                message.createdAt());
    }
}
