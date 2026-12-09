package com.chaos.security.redis.authorization;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * AES-256-GCM JWKSet 保护器。
 *
 * <p>存储格式：{@code chaos-jwk-enc:v1:} + Base64(12 字节随机 IV || 密文 || 128 位认证标签)。版本前缀用于区分
 * 历史明文值与后续可能的格式升级；不带前缀的值按历史明文读取；是否迁移为密文由 {@link RedisJwkSource#setMigratePlaintext(boolean)} 控制。</p>
 *
 * <p>密钥来源：配置值是 Base64 且解码后恰好 32 字节时直接作为 AES-256 密钥（推荐，{@code openssl rand -base64 32}）；
 * 否则视为口令，要求至少 32 个字符，经 SHA-256 派生 256 位密钥。所有授权服务器实例必须使用同一密钥。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class AesGcmJwkSetProtector implements JwkSetProtector {

    /**
     * 加密值前缀（含格式版本）。
     */
    public static final String PREFIX = "chaos-jwk-enc:v1:";

    private static final int MIN_PASSPHRASE_LENGTH = 32;

    private static final int KEY_BYTES = 32;

    private static final int IV_BYTES = 12;

    private static final int TAG_BITS = 128;

    private static final byte[] ASSOCIATED_DATA = "chaos:authorization:jwk-set:v1".getBytes(StandardCharsets.US_ASCII);

    private final SecretKey key;

    private final SecureRandom random = new SecureRandom();

    /**
     * 使用配置的密钥创建保护器。
     *
     * @param secret Base64 编码的 32 字节密钥，或至少 32 个字符的口令
     * @throws IllegalArgumentException 密钥为空或过短
     */
    public AesGcmJwkSetProtector(String secret) {
        this.key = new SecretKeySpec(deriveKey(secret), "AES");
    }

    @Override
    public String protect(String jwkSetJson) {
        if (jwkSetJson == null) {
            return null;
        }
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(ASSOCIATED_DATA);
            byte[] encrypted = cipher.doFinal(jwkSetJson.getBytes(StandardCharsets.UTF_8));
            byte[] payload = ByteBuffer.allocate(iv.length + encrypted.length).put(iv).put(encrypted).array();
            return PREFIX + Base64.getEncoder().encodeToString(payload);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("JWKSet 加密失败", ex);
        }
    }

    @Override
    public String unprotect(String storedValue) {
        if (!isEncryptedFormat(storedValue)) {
            return storedValue;
        }
        try {
            byte[] payload = Base64.getDecoder().decode(storedValue.substring(PREFIX.length()).trim());
            if (payload.length <= IV_BYTES) {
                throw new IllegalStateException("Redis 中的加密 JWKSet 格式非法");
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, payload, 0, IV_BYTES));
            cipher.updateAAD(ASSOCIATED_DATA);
            byte[] plain = cipher.doFinal(payload, IV_BYTES, payload.length - IV_BYTES);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            throw new IllegalStateException("Redis 中的 JWKSet 无法解密：确认所有授权服务器实例配置了相同的 "
                    + "chaos.authorization.jwk.redis-encryption-key，且值未被篡改", ex);
        }
    }

    @Override
    public boolean isProtected(String storedValue) {
        return isEncryptedFormat(storedValue);
    }

    /**
     * 判断存储值是否为本格式的加密值。
     */
    static boolean isEncryptedFormat(String storedValue) {
        return storedValue != null && storedValue.startsWith(PREFIX);
    }

    private static byte[] deriveKey(String secret) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalArgumentException("JWKSet 加密密钥不能为空");
        }
        String trimmed = secret.trim();
        byte[] decoded = tryDecodeBase64(trimmed);
        if (decoded != null && decoded.length == KEY_BYTES) {
            return decoded;
        }
        if (trimmed.length() < MIN_PASSPHRASE_LENGTH) {
            throw new IllegalArgumentException("JWKSet 加密密钥过短：请使用 Base64 编码的 32 字节随机密钥"
                    + "（openssl rand -base64 32），或至少 " + MIN_PASSPHRASE_LENGTH + " 个字符的随机口令");
        }
        try {
            return MessageDigest.getInstance("SHA-256").digest(trimmed.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", ex);
        }
    }

    private static byte[] tryDecodeBase64(String value) {
        try {
            return Base64.getDecoder().decode(value);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
