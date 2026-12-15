package com.chaos.mybatis.crypto;

import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;

/**
 * 供 {@link EncryptedStringTypeHandler} 获取加密器的全局入口。
 *
 * <p>MyBatis 自己实例化 TypeHandler，无法注入 Spring Bean，因此由自动装配在启动时调用 {@link #install(FieldEncryptor)}。
 * 业务代码计算盲索引时注入 {@link FieldEncryptor} Bean，不要使用本类。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class FieldEncryptors {

    private static volatile FieldEncryptor current;

    private FieldEncryptors() {
    }

    /**
     * 安装全局加密器。
     *
     * @param encryptor 加密器
     */
    public static void install(FieldEncryptor encryptor) {
        current = encryptor;
    }

    /**
     * 返回当前已安装的全局加密器；尚未安装时返回 {@code null}。
     *
     * @return 当前加密器或 {@code null}
     */
    public static FieldEncryptor currentOrNull() {
        return current;
    }

    /**
     * 返回全局加密器。
     *
     * @return 加密器
     * @throws ChaosDiagnosticException 未开启字段加密
     */
    public static FieldEncryptor current() {
        FieldEncryptor encryptor = current;
        if (encryptor == null) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "实体字段使用了 EncryptedStringTypeHandler，但字段加密未开启",
                    "chaos.mybatis.encryption.enabled 为 false，或未配置密钥",
                    "配置 chaos.mybatis.encryption.enabled=true、keys 与 primary-key-id（密钥通过环境变量注入）"));
        }
        return encryptor;
    }
}
