package com.chaos.security.api.mfa;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 动态口令密钥的 AES-256-GCM 加解密，密文格式为 {@code enc:v1:} + Base64(IV + 密文)。
 *
 * <p>签发令牌的服务与管理用户的服务共用这一份实现，密文可以互相解密。没有前缀的内容按历史明文返回；
 * 未配置密钥时不加密，只适合本地开发，生产环境必须配置。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public final class MfaSecretCipher {

    public static final String CIPHERTEXT_PREFIX = "enc:v1:";

    private static final String ALGORITHM = "AES/GCM/NoPadding";

    private static final int KEY_BYTES = 32;

    private static final int IV_BYTES = 12;

    private static final int TAG_BITS = 128;

    private static final SecureRandom RANDOM = new SecureRandom();

    private final SecretKeySpec keySpec;

    /**
     * 创建加解密器。
     *
     * @param base64Key Base64 编码的 32 字节密钥，为空时不加密
     */
    public MfaSecretCipher(String base64Key) {
        if (base64Key == null || base64Key.isBlank()) {
            this.keySpec = null;
            return;
        }
        byte[] key = Base64.getDecoder().decode(base64Key.trim());
        if (key.length != KEY_BYTES) {
            throw new IllegalArgumentException("MFA secret key must decode to 32 bytes (AES-256)");
        }
        this.keySpec = new SecretKeySpec(key, "AES");
    }

    /**
     * 加密密钥；为空、已加密或未配置密钥时原样返回。
     */
    public String encrypt(String plaintext) {
        if (plaintext == null || plaintext.isBlank() || keySpec == null || plaintext.startsWith(CIPHERTEXT_PREFIX)) {
            return plaintext;
        }
        try {
            byte[] iv = new byte[IV_BYTES];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(ALGORITHM);
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, new GCMParameterSpec(TAG_BITS, iv));
            byte[] cipherBytes = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            ByteBuffer buffer = ByteBuffer.allocate(iv.length + cipherBytes.length);
            buffer.put(iv);
            buffer.put(cipherBytes);
            return CIPHERTEXT_PREFIX + Base64.getEncoder().encodeToString(buffer.array());
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to encrypt MFA secret", ex);
        }
    }

    /**
     * 解密密钥；没有密文前缀时按历史明文返回，密钥不匹配或密文被篡改时抛出异常。
     */
    public String decrypt(String stored) {
        if (stored == null || stored.isBlank()) {
            return null;
        }
        if (!stored.startsWith(CIPHERTEXT_PREFIX)) {
            return stored;
        }
        if (keySpec == null) {
            throw new IllegalStateException("MFA secret is encrypted but no MFA secret key is configured");
        }
        try {
            byte[] payload = Base64.getDecoder().decode(stored.substring(CIPHERTEXT_PREFIX.length()));
            if (payload.length <= IV_BYTES) {
                throw new IllegalArgumentException("Invalid encrypted MFA secret payload");
            }
            ByteBuffer buffer = ByteBuffer.wrap(payload);
            byte[] iv = new byte[IV_BYTES];
            buffer.get(iv);
            byte[] cipherBytes = new byte[buffer.remaining()];
            buffer.get(cipherBytes);
            Cipher cipher = Cipher.getInstance(ALGORITHM);
            cipher.init(Cipher.DECRYPT_MODE, keySpec, new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(cipherBytes), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            throw new IllegalStateException("Failed to decrypt MFA secret", ex);
        }
    }
}
