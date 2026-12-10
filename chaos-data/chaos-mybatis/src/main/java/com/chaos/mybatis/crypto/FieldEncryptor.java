package com.chaos.mybatis.crypto;

import com.chaos.core.annotation.Beta;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 数据库字段加密器：AES-256-GCM 加密存储，HMAC-SHA256 盲索引支持等值查询。
 *
 * <p>密文格式 {@code <keyId>:<Base64(iv(12) | 密文 | tag(16))>}。每次加密使用随机 IV，同一明文的密文不同，
 * 因此不能用密文列做等值查询；需要按手机号、身份证号查询时，另建一列保存 {@link #blindIndex(String)} 的结果并建索引。</p>
 *
 * <p>列绑定密文（v2，3.0.0 起）：{@link #encrypt(String, String, String)} 生成 {@code v2:<keyId>:<Base64(...)>}，
 * 附加认证数据为 keyId 加 {@code 表名.列名}。把一列的密文复制到另一列或另一张表（例如把别人的身份证号密文贴到自己的
 * 手机号列）时解密会失败；AAD 不含行主键，同一列内把密文复制到另一行仍能解密。v1 密文不带列绑定，
 * 存量 v1 数据迁移完成前，向 v2 列贴入任意 v1 密文同样能解密。v2 格式的值不走 {@code plaintextFallback}。v2 只对显式声明了表名和列名的字段生效（见 {@link EncryptedStringTypeHandler} 的子类用法），
 * v1 密文仍按原格式解密，存量数据不受影响；低于 3.0.0 的实例无法解密 v2 密文，所有实例升级后再启用。</p>
 *
 * <p>密钥轮换：新增密钥并把 {@code primaryKeyId} 指向它，新写入使用新密钥；旧数据按密文中的 keyId 用旧密钥解密，
 * 在下次更新时自然转为新密钥。旧密钥在全部数据重写前不能删除。盲索引密钥不能轮换（轮换后需要重算整列）。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public class FieldEncryptor {

    private static final int IV_LENGTH = 12;

    private static final int TAG_BITS = 128;

    private static final SecureRandom RANDOM = new SecureRandom();

    private static final String V2_PREFIX = "v2:";

    private final Map<String, SecretKeySpec> keys;

    private final String primaryKeyId;

    private final SecretKeySpec blindIndexKey;

    private final boolean plaintextFallback;

    /**
     * 创建字段加密器。
     *
     * @param keys 数据密钥，keyId → 32 字节 AES 密钥；keyId 只能包含字母、数字、下划线和中划线
     * @param primaryKeyId 加密新数据使用的 keyId
     * @param blindIndexKey 盲索引 HMAC 密钥，至少 32 字节；不使用盲索引时可为 {@code null}
     * @param plaintextFallback 解密时遇到非密文格式的值是否原样返回；只在存量明文数据迁移期间开启
     */
    public FieldEncryptor(Map<String, byte[]> keys, String primaryKeyId, byte[] blindIndexKey,
            boolean plaintextFallback) {
        Objects.requireNonNull(keys, "keys must not be null");
        this.keys = new HashMap<>();
        keys.forEach((keyId, key) -> {
            if (!keyId.matches("[A-Za-z0-9_-]+")) {
                throw new IllegalArgumentException("illegal encryption key id: " + keyId);
            }
            if (key == null || key.length != 32) {
                throw new IllegalArgumentException("encryption key " + keyId + " must be 32 bytes (AES-256)");
            }
            this.keys.put(keyId, new SecretKeySpec(key, "AES"));
        });
        if (!this.keys.containsKey(primaryKeyId)) {
            throw new IllegalArgumentException("primary key id " + primaryKeyId + " is not among the configured keys");
        }
        this.primaryKeyId = primaryKeyId;
        if (blindIndexKey != null && blindIndexKey.length < 32) {
            throw new IllegalArgumentException("blind index key must be at least 32 bytes");
        }
        this.blindIndexKey = blindIndexKey == null ? null : new SecretKeySpec(blindIndexKey, "HmacSHA256");
        this.plaintextFallback = plaintextFallback;
    }

    /**
     * 返回当前加密新数据使用的主密钥标识。
     *
     * @return 主密钥 ID
     */
    public String primaryKeyId() {
        return primaryKeyId;
    }

    /**
     * 判断给定存储值是否已经由当前主密钥（{@link #primaryKeyId()}）加密。
     *
     * @param stored 数据库原始列值
     * @return 已采用当前主密钥前缀加密时返回 {@code true}
     */
    public boolean isEncryptedWithPrimaryKey(String stored) {
        if (isColumnBound(stored)) {
            stored = stored.substring(V2_PREFIX.length());
        }
        String prefix = primaryKeyId + ":";
        if (stored == null || !stored.startsWith(prefix)) {
            return false;
        }
        String encoded = stored.substring(prefix.length());
        if (encoded.isEmpty()) {
            return false;
        }
        try {
            byte[] decoded = Base64.getDecoder().decode(encoded);
            return decoded.length >= IV_LENGTH + (TAG_BITS / 8);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    /**
     * 加密。
     *
     * @param plaintext 明文，{@code null} 原样返回
     * @return 密文
     */
    public String encrypt(String plaintext) {
        return encrypt(plaintext, null);
    }

    /**
     * 加密为绑定到 {@code 表名.列名} 的 v2 密文：密文只能用同一表名、列名解密。
     *
     * @param plaintext 明文，{@code null} 原样返回
     * @param table 表名（大小写不敏感）
     * @param column 列名（大小写不敏感）
     * @return v2 密文
     * @since 3.0.0
     */
    public String encrypt(String plaintext, String table, String column) {
        return encrypt(plaintext, columnContext(table, column));
    }

    /**
     * 解密 v2 密文，并校验它绑定的表名和列名；v1 密文按原格式解密。
     *
     * @param stored 数据库中的值，{@code null} 原样返回
     * @param table 表名（大小写不敏感）
     * @param column 列名（大小写不敏感）
     * @return 明文
     * @throws IllegalStateException 格式错误、密钥不存在、密文被篡改或绑定的表名列名不一致
     * @since 3.0.0
     */
    public String decrypt(String stored, String table, String column) {
        return decrypt(stored, columnContext(table, column));
    }

    /**
     * 是否为绑定了表名列名的 v2 密文。
     *
     * @param stored 数据库原始列值
     * @return v2 密文返回 {@code true}
     * @since 3.0.0
     */
    public static boolean isColumnBound(String stored) {
        // v1 的 keyId 不含冒号且 Base64 部分不含冒号，所以只有 v2 形如 "v2:<keyId>:<payload>"（keyId 恰好为 v2 的 v1 密文只有一个冒号）
        return stored != null && stored.startsWith(V2_PREFIX) && stored.indexOf(':', V2_PREFIX.length()) > 0;
    }

    private static String columnContext(String table, String column) {
        if (table == null || table.isBlank() || column == null || column.isBlank()) {
            throw new IllegalArgumentException("table and column must not be blank for column-bound encryption");
        }
        return table.strip().toLowerCase(Locale.ROOT) + "." + column.strip().toLowerCase(Locale.ROOT);
    }

    private static byte[] aad(String keyId, String context) {
        return (context == null ? keyId : V2_PREFIX + keyId + "|" + context).getBytes(StandardCharsets.UTF_8);
    }

    private String encrypt(String plaintext, String context) {
        if (plaintext == null) {
            return null;
        }
        try {
            byte[] iv = new byte[IV_LENGTH];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, keys.get(primaryKeyId), new GCMParameterSpec(TAG_BITS, iv));
            // keyId 作为附加认证数据：篡改密文前缀换成其他密钥时解密会失败。
            cipher.updateAAD(aad(primaryKeyId, context));
            byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] payload = ByteBuffer.allocate(iv.length + encrypted.length).put(iv).put(encrypted).array();
            return (context == null ? "" : V2_PREFIX) + primaryKeyId + ":" + Base64.getEncoder().encodeToString(payload);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("field encryption failed", ex);
        }
    }

    /**
     * 解密。
     *
     * @param stored 数据库中的值，{@code null} 原样返回
     * @return 明文
     * @throws IllegalStateException 格式错误、密钥不存在或密文被篡改（开启 plaintextFallback 时格式错误的值原样返回；
     *                               v2 格式的值不走明文兜底），或值是需要表名列名的 v2 密文
     */
    public String decrypt(String stored) {
        return decrypt(stored, (String) null);
    }

    private String decrypt(String stored, String context) {
        if (stored == null) {
            return null;
        }
        if (isColumnBound(stored)) {
            // v2 格式已经明确是密文：密钥未知、Base64 损坏都按错误处理，不走明文兜底，
            // 否则去掉前缀后的残片会被当成明文返回、下次写入时再被加密落库。
            if (context == null) {
                throw new IllegalStateException("value is a column-bound (v2) ciphertext: decrypt it with its table and column");
            }
            return decryptPayload(stored.substring(V2_PREFIX.length()), context, stored, false);
        }
        return decryptPayload(stored, null, stored, plaintextFallback);
    }

    private String decryptPayload(String payloadWithKeyId, String context, String original, boolean fallback) {
        int separator = payloadWithKeyId.indexOf(':');
        SecretKeySpec key = separator > 0 ? keys.get(payloadWithKeyId.substring(0, separator)) : null;
        if (key == null) {
            if (fallback) {
                return original;
            }
            throw new IllegalStateException("value is not a ciphertext produced by FieldEncryptor or its key id is unknown");
        }
        try {
            byte[] payload = Base64.getDecoder().decode(payloadWithKeyId.substring(separator + 1));
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, payload, 0, IV_LENGTH));
            cipher.updateAAD(aad(payloadWithKeyId.substring(0, separator), context));
            byte[] plain = cipher.doFinal(payload, IV_LENGTH, payload.length - IV_LENGTH);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            if (fallback && ex instanceof IllegalArgumentException) {
                return original;
            }
            throw new IllegalStateException("field decryption failed: ciphertext is corrupted or was tampered with", ex);
        }
    }

    /**
     * 计算盲索引：对规范化后的值（Unicode NFKC、去首尾空白、转小写）做 HMAC-SHA256，返回 64 位十六进制。
     *
     * <p>写入时与密文列一起保存，查询时用同样的方法计算后做等值匹配。只支持等值查询，不支持模糊查询。</p>
     *
     * @param plaintext 明文，{@code null} 返回 {@code null}
     * @return 盲索引
     */
    public String blindIndex(String plaintext) {
        if (plaintext == null) {
            return null;
        }
        if (blindIndexKey == null) {
            throw new IllegalStateException("blind index key is not configured: set chaos.mybatis.encryption.blind-index-key");
        }
        try {
            String normalized = Normalizer.normalize(plaintext, Normalizer.Form.NFKC).strip().toLowerCase(Locale.ROOT);
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(blindIndexKey);
            return HexFormat.of().formatHex(mac.doFinal(normalized.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("blind index computation failed", ex);
        }
    }
}
