package com.chaos.authorization.mfa;

import java.util.Optional;

/**
 * 读取用户的动态口令密钥，由业务实现；密钥应加密保存，在这里解密后返回。
 *
 * @author Michael
 * @since 4.4.0
 */
@FunctionalInterface
public interface TotpSecretSource {

    /**
     * 查询密钥。
     *
     * @return Base32 密钥，没有绑定（包括绑定尚未确认）时为空；读取失败时抛出异常
     */
    Optional<String> findSecret(String tenantId, String userId);
}
