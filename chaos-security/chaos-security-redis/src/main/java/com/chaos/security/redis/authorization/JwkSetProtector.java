package com.chaos.security.redis.authorization;

/**
 * 写入 Redis 前对 JWKSet JSON（含签名私钥）做信封保护的 SPI。
 *
 * <p>{@link RedisJwkSource} 写入时调用 {@link #protect(String)}，读取时调用 {@link #unprotect(String)}。
 * 实现必须能识别未加密的历史明文值并原样返回，以便滚动升级期间与未配置密钥的旧实例共存：
 * {@link RedisJwkSource} 默认保持 Redis 中现有值的格式（明文仍写明文），只有显式开启
 * {@link RedisJwkSource#setMigratePlaintext(boolean)} 后才把明文迁移为密文。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public interface JwkSetProtector {

    /**
     * 保护 JWKSet JSON，返回写入 Redis 的值。
     *
     * @param jwkSetJson 含私钥的 JWKSet JSON
     * @return 写入 Redis 的值
     */
    String protect(String jwkSetJson);

    /**
     * 还原 Redis 中保存的值为 JWKSet JSON；历史明文值原样返回。
     *
     * @param storedValue Redis 中保存的值
     * @return JWKSet JSON
     * @throws IllegalStateException 值已加密但无法解密（密钥不匹配、内容被篡改或未配置密钥）
     */
    String unprotect(String storedValue);

    /**
     * 存储值是否已经过本保护器加密；返回 {@code false} 的值视为历史明文，仅在开启迁移时被重新加密。
     *
     * @param storedValue Redis 中保存的值
     * @return 已加密返回 {@code true}
     */
    boolean isProtected(String storedValue);

    /**
     * 是否真正加密；明文保护器返回 {@code false}。
     */
    default boolean encrypting() {
        return true;
    }

    /**
     * 不加密的保护器（兼容旧版本行为）：写入明文；读到加密值时报错并提示配置密钥。
     */
    static JwkSetProtector plaintext() {
        return PlaintextJwkSetProtector.INSTANCE;
    }
}
