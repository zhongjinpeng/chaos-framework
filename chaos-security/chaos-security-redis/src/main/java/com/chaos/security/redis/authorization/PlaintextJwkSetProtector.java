package com.chaos.security.redis.authorization;

/**
 * 明文 JWKSet 保护器：未配置加密密钥时使用，保持旧版本的明文存储行为。
 *
 * @author Michael
 * @since 1.0.0
 */
final class PlaintextJwkSetProtector implements JwkSetProtector {

    static final PlaintextJwkSetProtector INSTANCE = new PlaintextJwkSetProtector();

    private PlaintextJwkSetProtector() {
    }

    @Override
    public String protect(String jwkSetJson) {
        return jwkSetJson;
    }

    @Override
    public String unprotect(String storedValue) {
        if (AesGcmJwkSetProtector.isEncryptedFormat(storedValue)) {
            throw new IllegalStateException("Redis 中的 JWKSet 已加密，但当前未配置解密密钥："
                    + "请配置 chaos.authorization.jwk.redis-encryption-key（与写入时相同）");
        }
        return storedValue;
    }

    @Override
    public boolean isProtected(String storedValue) {
        return true;
    }

    @Override
    public boolean encrypting() {
        return false;
    }
}
