package com.chaos.authorization.email;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.authorization.core.ChaosAuthorizationUserService;
import com.chaos.authorization.grant.ChaosAuthorizationGrantTypes;
import com.chaos.authorization.password.InMemoryLoginFailureLimiter;
import com.chaos.security.api.auth.LoginUser;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;

/**
 * {@link EmailCodeGrantAuthenticationHandler} 单元测试。
 *
 * @author Michael
 * @since 4.3.0
 */
class EmailCodeGrantAuthenticationHandlerTest {

    private final LoginUser expectedUser = new LoginUser("1001", "alice", "tenant-a", Set.of("user"), Set.of());

    private final AtomicReference<String> loadedEmail = new AtomicReference<>();

    private final ChaosAuthorizationUserService userService = new ChaosAuthorizationUserService() {
        @Override
        public LoginUser authenticateByUsername(String username, String password) {
            throw new UnsupportedOperationException();
        }

        @Override
        public LoginUser loadByMobile(String mobile) {
            throw new UnsupportedOperationException();
        }

        @Override
        public LoginUser loadByEmail(String tenant, String email) {
            loadedEmail.set(tenant + "|" + email);
            if (email.startsWith("disabled")) {
                throw new DisabledException("disabled");
            }
            return expectedUser;
        }
    };

    private final EmailCodeVerifier verifier = (tenant, email, code) -> "123456".equals(code);

    @Test
    void shouldVerifyCodeAndLoadUserByNormalizedEmail() {
        EmailCodeGrantAuthenticationHandler handler = new EmailCodeGrantAuthenticationHandler(userService, verifier, null);

        assertThat(handler.grantType()).isEqualTo(ChaosAuthorizationGrantTypes.EMAIL_CODE);
        assertThat(handler.authenticate(Map.of("email", " Alice@Example.com ", "code", "123456", "tenant_id", "t1")))
                .isEqualTo(expectedUser);
        assertThat(loadedEmail.get()).isEqualTo("t1|alice@example.com");
    }

    @Test
    void shouldMapErrors() {
        EmailCodeGrantAuthenticationHandler handler = new EmailCodeGrantAuthenticationHandler(userService, verifier, null);

        assertThatThrownBy(() -> handler.authenticate(Map.of("email", "alice@example.com", "code", "000000")))
                .isInstanceOfSatisfying(OAuth2AuthenticationException.class, ex -> {
                    assertThat(ex.getError().getErrorCode()).isEqualTo(OAuth2ErrorCodes.INVALID_GRANT);
                    assertThat(ex.getError().getDescription()).isEqualTo("invalid email code");
                });
        assertThatThrownBy(() -> handler.authenticate(Map.of("code", "123456")))
                .isInstanceOfSatisfying(OAuth2AuthenticationException.class, ex ->
                        assertThat(ex.getError().getErrorCode()).isEqualTo(OAuth2ErrorCodes.INVALID_REQUEST));
        assertThatThrownBy(() -> handler.authenticate(Map.of("email", "disabled@example.com", "code", "123456")))
                .isInstanceOfSatisfying(OAuth2AuthenticationException.class, ex ->
                        assertThat(ex.getError().getDescription()).isEqualTo("email user is unavailable"));
    }

    @Test
    void shouldLockAfterRepeatedFailuresAcrossEmailCase() {
        EmailCodeGrantAuthenticationHandler handler = new EmailCodeGrantAuthenticationHandler(
                userService, verifier, new InMemoryLoginFailureLimiter(2, Duration.ofMinutes(10), 100));

        for (String email : new String[] {"alice@example.com", "ALICE@example.com"}) {
            assertThatThrownBy(() -> handler.authenticate(Map.of("email", email, "code", "000000")))
                    .isInstanceOf(OAuth2AuthenticationException.class);
        }
        assertThatThrownBy(() -> handler.authenticate(Map.of("email", "Alice@Example.com", "code", "123456")))
                .isInstanceOfSatisfying(OAuth2AuthenticationException.class, ex ->
                        assertThat(ex.getError().getDescription())
                                .isEqualTo("too many failed email verification attempts, please try again later"));
    }

    @Test
    void defaultLoadByEmailIsUnsupported() {
        ChaosAuthorizationUserService mobileOnly = new ChaosAuthorizationUserService() {
            @Override
            public LoginUser authenticateByUsername(String username, String password) {
                return expectedUser;
            }

            @Override
            public LoginUser loadByMobile(String mobile) {
                return expectedUser;
            }
        };

        assertThatThrownBy(() -> mobileOnly.loadByEmail("", "alice@example.com"))
                .isInstanceOf(AuthenticationServiceException.class);
    }
}
