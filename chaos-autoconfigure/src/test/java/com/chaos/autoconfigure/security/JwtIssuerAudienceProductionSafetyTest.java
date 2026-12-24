package com.chaos.autoconfigure.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/**
 * Servlet 资源服务器生产环境必须限定 JWT 签发方与受众的检查测试。
 */
class JwtIssuerAudienceProductionSafetyTest {

    private static final String JWT = "spring.security.oauth2.resourceserver.jwt.";

    @Test
    void productionJwtValidationWithoutIssuerOrAudienceIsAViolation() {
        MockEnvironment jwkOnly = production().withProperty(JWT + "jwk-set-uri", "https://auth.example.com/jwks");
        MockEnvironment issuerOnly = production().withProperty(JWT + "issuer-uri", "https://auth.example.com");

        assertThat(ChaosSecurityAutoConfiguration.jwtIssuerAudienceViolations(jwkOnly)).singleElement()
                .asString().contains("jwt-issuer-audience-unrestricted");
        assertThat(ChaosSecurityAutoConfiguration.jwtIssuerAudienceViolations(issuerOnly)).hasSize(1);
    }

    @Test
    void issuerAndAudienceTogetherPass() {
        MockEnvironment complete = production()
                .withProperty(JWT + "issuer-uri", "https://auth.example.com")
                .withProperty(JWT + "audiences", "order-service");

        assertThat(ChaosSecurityAutoConfiguration.jwtIssuerAudienceViolations(complete)).isEmpty();
    }

    @Test
    void opaqueTokensNonProductionAndNamedAllowanceAreNotViolations() {
        MockEnvironment opaque = production()
                .withProperty("chaos.security.token.type", "opaque")
                .withProperty(JWT + "jwk-set-uri", "https://auth.example.com/jwks");
        MockEnvironment allowed = production()
                .withProperty(JWT + "jwk-set-uri", "https://auth.example.com/jwks")
                .withProperty("chaos.production-safety.allowed-unsafe-defaults", "jwt-issuer-audience-unrestricted");
        MockEnvironment development = new MockEnvironment()
                .withProperty(JWT + "jwk-set-uri", "https://auth.example.com/jwks");
        development.setActiveProfiles("dev");
        MockEnvironment noDecoder = production();

        assertThat(ChaosSecurityAutoConfiguration.jwtIssuerAudienceViolations(opaque)).isEmpty();
        assertThat(ChaosSecurityAutoConfiguration.jwtIssuerAudienceViolations(allowed)).isEmpty();
        assertThat(ChaosSecurityAutoConfiguration.jwtIssuerAudienceViolations(development)).isEmpty();
        assertThat(ChaosSecurityAutoConfiguration.jwtIssuerAudienceViolations(noDecoder)).isEmpty();
    }

    private static MockEnvironment production() {
        return new MockEnvironment().withProperty("chaos.production-safety.production-mode", "true");
    }
}
