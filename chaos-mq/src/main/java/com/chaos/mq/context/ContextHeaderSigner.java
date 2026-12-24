package com.chaos.mq.context;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.MessageHeaders;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 上下文消息头签名器：发布端给消息头里的租户、用户做 HMAC-SHA256 签名，消费端验签后才还原。
 *
 * <p>租户 / 用户消息头会驱动 MyBatis 租户改写与数据权限，而 topic 白名单只能表达"这个 topic 只有内部服务会写"。
 * 共享集群、外部系统可投递的 topic 上，白名单无法区分内部消息与伪造消息；签名把信任从"topic"收窄到
 * "持有密钥的发布方"。</p>
 *
 * <p>签名内容为版本号、消息 ID、topic、租户 ID、用户 ID（各字段带长度前缀，避免拼接歧义），写入消息头
 * {@link MessageHeaders#CONTEXT_SIGNATURE}，格式 {@code v1.<Base64URL(HMAC-SHA256)>}。签名绑定消息 ID 与 topic，
 * 因此截获的签名不能挪到其他 topic 或其他消息上；它不覆盖消息体，原消息被原样重投属于正常的重复投递，由消费幂等处理。</p>
 *
 * <p>密钥轮换：新密钥放在签名密钥位置，旧密钥列入验签用的历史密钥；待在途消息消费完后再移除旧密钥。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public final class ContextHeaderSigner {

    /**
     * 密钥最小长度（字节）。
     */
    public static final int MIN_SECRET_BYTES = 32;

    private static final String VERSION = "v1";

    private static final String ALGORITHM = "HmacSHA256";

    private final byte[] signingKey;

    private final List<byte[]> verificationKeys;

    /**
     * 验签结果。
     */
    public enum Verification {
        /**
         * 签名存在且与消息内容一致。
         */
        VALID,
        /**
         * 签名存在但不匹配：消息头被篡改、伪造，或发布方使用了未知密钥。
         */
        INVALID,
        /**
         * 消息没有签名头。
         */
        MISSING
    }

    /**
     * 创建签名器。
     *
     * @param secret 签名密钥，UTF-8 编码后至少 {@value #MIN_SECRET_BYTES} 字节
     * @param previousSecrets 仅用于验签的历史密钥（密钥轮换期间使用），可为 {@code null}
     * @throws IllegalArgumentException 密钥为空或过短
     */
    public ContextHeaderSigner(String secret, Collection<String> previousSecrets) {
        this.signingKey = keyBytes(secret, "secret");
        List<byte[]> keys = new ArrayList<>();
        keys.add(signingKey);
        if (previousSecrets != null) {
            for (String previous : previousSecrets) {
                if (previous != null && !previous.isBlank()) {
                    keys.add(keyBytes(previous, "previous secret"));
                }
            }
        }
        this.verificationKeys = List.copyOf(keys);
    }

    /**
     * 给消息头中的租户 / 用户签名。
     *
     * <p>消息头里没有租户也没有用户时无需签名，原样返回；已带签名头的消息（outbox 写入时已签名、派发时再次经过发布器）
     * 也原样返回，不会用派发线程的身份重新背书。</p>
     *
     * @param message 已合并上下文消息头的消息
     * @param <T> 消息体类型
     * @return 带签名头的消息，或原消息
     */
    public <T> MessageEnvelope<T> sign(MessageEnvelope<T> message) {
        Map<String, String> headers = message.headers();
        if (headers.containsKey(MessageHeaders.CONTEXT_SIGNATURE)
                || (isBlank(headers.get(ChaosHeaders.TENANT_ID)) && isBlank(headers.get(ChaosHeaders.USER_ID)))) {
            return message;
        }
        Map<String, String> signed = new LinkedHashMap<>(headers);
        signed.put(MessageHeaders.CONTEXT_SIGNATURE, VERSION + "." + encode(mac(signingKey, canonical(message))));
        return new MessageEnvelope<>(message.messageId(), message.topic(), message.tag(), message.payload(), signed,
                message.createdAt());
    }

    /**
     * 校验消息头中的上下文签名。
     *
     * @param message 收到的消息
     * @return 验签结果
     */
    public Verification verify(MessageEnvelope<?> message) {
        String signature = message.headers().get(MessageHeaders.CONTEXT_SIGNATURE);
        if (isBlank(signature)) {
            return Verification.MISSING;
        }
        String prefix = VERSION + ".";
        if (!signature.startsWith(prefix)) {
            return Verification.INVALID;
        }
        byte[] provided;
        try {
            provided = Base64.getUrlDecoder().decode(signature.substring(prefix.length()));
        } catch (IllegalArgumentException ex) {
            return Verification.INVALID;
        }
        byte[] canonical = canonical(message);
        boolean matched = false;
        for (byte[] key : verificationKeys) {
            // 不提前退出，避免通过耗时差异推断命中的是第几把密钥。
            matched |= MessageDigest.isEqual(mac(key, canonical), provided);
        }
        return matched ? Verification.VALID : Verification.INVALID;
    }

    private static byte[] canonical(MessageEnvelope<?> message) {
        StringBuilder canonical = new StringBuilder(128);
        append(canonical, VERSION);
        append(canonical, message.messageId());
        append(canonical, message.topic());
        append(canonical, message.headers().get(ChaosHeaders.TENANT_ID));
        append(canonical, message.headers().get(ChaosHeaders.USER_ID));
        return canonical.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void append(StringBuilder canonical, String value) {
        String normalized = value == null ? "" : value;
        canonical.append(normalized.length()).append(':').append(normalized).append('\n');
    }

    private static byte[] mac(byte[] key, byte[] content) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(key, ALGORITHM));
            return mac.doFinal(content);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HmacSHA256 is not available", ex);
        }
    }

    private static String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static byte[] keyBytes(String secret, String name) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalArgumentException("context header signature " + name + " must not be blank");
        }
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < MIN_SECRET_BYTES) {
            throw new IllegalArgumentException("context header signature " + name + " must be at least "
                    + MIN_SECRET_BYTES + " bytes");
        }
        return bytes;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
