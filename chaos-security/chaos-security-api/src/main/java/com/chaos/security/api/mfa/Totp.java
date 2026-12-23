package com.chaos.security.api.mfa;

import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Locale;
import java.util.OptionalLong;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * RFC 6238 动态口令：HMAC-SHA1、6 位、30 秒，与常见的身份验证器 App 兼容。
 *
 * @author Michael
 * @since 4.4.0
 */
public final class Totp {

    /** 时间步长（秒）。 */
    public static final int PERIOD_SECONDS = 30;

    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

    private static final int SECRET_BYTES = 20;

    private static final SecureRandom RANDOM = new SecureRandom();

    private Totp() {
    }

    /**
     * 生成 160 位随机密钥（Base32）。密钥等同于密码，必须加密保存。
     */
    public static String generateSecret() {
        byte[] bytes = new byte[SECRET_BYTES];
        RANDOM.nextBytes(bytes);
        return encode(bytes);
    }

    /**
     * 生成供身份验证器扫码的地址。
     *
     * @param issuer  系统名称
     * @param account 账号
     * @param secret  Base32 密钥
     */
    public static String provisioningUri(String issuer, String account, String secret) {
        return "otpauth://totp/" + url(issuer) + ":" + url(account) + "?secret=" + secret + "&issuer=" + url(issuer)
                + "&algorithm=SHA1&digits=6&period=" + PERIOD_SECONDS;
    }

    /**
     * 校验口令，允许前后各一个时间步的时钟偏差。
     *
     * @return 匹配的时间步，调用方用它防止同一口令重复使用；不匹配时为空
     */
    public static OptionalLong match(String secret, String code, Instant now) {
        if (code == null || !code.matches("[0-9]{6}")) {
            return OptionalLong.empty();
        }
        byte[] key = decode(secret);
        long current = Math.floorDiv(now.getEpochSecond(), PERIOD_SECONDS);
        OptionalLong matched = OptionalLong.empty();
        for (long step = current - 1; step <= current + 1; step++) {
            if (MessageDigest.isEqual(code(key, step).getBytes(StandardCharsets.US_ASCII),
                    code.getBytes(StandardCharsets.US_ASCII))) {
                matched = OptionalLong.of(step);
            }
        }
        return matched;
    }

    /**
     * 计算指定时刻的口令，供测试与命令行工具使用；校验请用 {@link #match}。
     *
     * @param secret Base32 密钥
     * @param now 时刻
     * @return 6 位口令
     */
    public static String generate(String secret, Instant now) {
        return code(decode(secret), Math.floorDiv(now.getEpochSecond(), PERIOD_SECONDS));
    }

    private static String code(byte[] key, long step) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            byte[] hash = mac.doFinal(ByteBuffer.allocate(Long.BYTES).putLong(step).array());
            int offset = hash[hash.length - 1] & 0x0f;
            int value = ByteBuffer.wrap(hash, offset, Integer.BYTES).getInt() & 0x7fffffff;
            return String.format(Locale.ROOT, "%06d", value % 1_000_000);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA1 is not available", e);
        }
    }

    private static String encode(byte[] bytes) {
        StringBuilder result = new StringBuilder();
        int buffer = 0;
        int bits = 0;
        for (byte value : bytes) {
            buffer = buffer << 8 | value & 0xff;
            bits += 8;
            while (bits >= 5) {
                bits -= 5;
                result.append(ALPHABET.charAt(buffer >> bits & 0x1f));
            }
        }
        if (bits > 0) {
            result.append(ALPHABET.charAt(buffer << 5 - bits & 0x1f));
        }
        return result.toString();
    }

    private static byte[] decode(String secret) {
        String text = secret.replaceAll("[\\s=-]", "").toUpperCase(Locale.ROOT);
        ByteBuffer result = ByteBuffer.allocate(text.length() * 5 / 8);
        int buffer = 0;
        int bits = 0;
        for (char value : text.toCharArray()) {
            int index = ALPHABET.indexOf(value);
            if (index < 0) {
                throw new IllegalArgumentException("TOTP secret is not valid Base32");
            }
            buffer = buffer << 5 | index;
            bits += 5;
            if (bits >= 8) {
                bits -= 8;
                result.put((byte) (buffer >> bits));
            }
        }
        if (result.capacity() == 0) {
            throw new IllegalArgumentException("TOTP secret is empty");
        }
        return result.array();
    }

    private static String url(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
