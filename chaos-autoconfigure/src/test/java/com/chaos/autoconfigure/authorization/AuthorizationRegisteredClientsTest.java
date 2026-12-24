package com.chaos.autoconfigure.authorization;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.core.diagnostic.ChaosDiagnosticException;
import org.junit.jupiter.api.Test;

/**
 * 配置文件中客户端密钥的启动期校验。
 */
class AuthorizationRegisteredClientsTest {

    /**
     * 格式非法的 {bcrypt} 摘要在启动阶段被拒绝；合法摘要与其他编码前缀不受影响。
     */
    @Test
    void shouldRejectMalformedBcryptClientSecret() {
        assertThatThrownBy(() -> AuthorizationRegisteredClients.requireWellFormedBcryptSecret(
                "gateway", "{bcrypt}CHANGE_ME_NOT_A_VALID_BCRYPT_HASH"))
                .isInstanceOf(ChaosDiagnosticException.class)
                .hasMessageContaining("gateway");
        assertThatThrownBy(() -> AuthorizationRegisteredClients.requireWellFormedBcryptSecret(
                "gateway", "{bcrypt}$2a$10$tooShort"))
                .isInstanceOf(ChaosDiagnosticException.class);

        assertThatCode(() -> AuthorizationRegisteredClients.requireWellFormedBcryptSecret(
                "gateway", "{bcrypt}$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy"))
                .doesNotThrowAnyException();
        assertThatCode(() -> AuthorizationRegisteredClients.requireWellFormedBcryptSecret(
                "gateway", "{noop}dev-secret")).doesNotThrowAnyException();
        assertThatCode(() -> AuthorizationRegisteredClients.requireWellFormedBcryptSecret(
                "gateway", "{pbkdf2}anything")).doesNotThrowAnyException();
        assertThatCode(() -> AuthorizationRegisteredClients.requireWellFormedBcryptSecret("gateway", null))
                .doesNotThrowAnyException();
    }
}
