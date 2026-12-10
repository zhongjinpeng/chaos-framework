package com.chaos.autoconfigure.diagnostics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.core.diagnostic.ChaosDiagnosticException;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

/**
 * 旧配置键检测测试。
 */
class ChaosRenamedPropertiesTest {

    private final ChaosRenamedProperties renamed = ChaosRenamedProperties.load();

    @Test
    void shouldDetectKebabCaseKeyAndPointToNewKey() {
        List<String> findings = renamed.find(environment(Map.of("chaos.web.reactive.xss-enabled", "false")));

        assertThat(findings).singleElement().asString()
                .startsWith("chaos.web.reactive.xss-enabled → chaos.web.xss-enabled");
    }

    @Test
    void shouldDetectCamelCaseKey() {
        List<String> findings = renamed.find(environment(Map.of("chaos.gateway.authEnabled", "false")));

        assertThat(findings).singleElement().asString().contains("→ chaos.security.enabled");
    }

    @Test
    void shouldDetectEnvironmentVariableForm() {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new SystemEnvironmentPropertySource(
                "test-systemEnvironment", Map.of("CHAOS_WEB_REACTIVE_XSSENABLED", "false")));
        ConfigurationPropertySources.attach(environment);

        assertThat(renamed.find(environment)).singleElement().asString().contains("→ chaos.web.xss-enabled");
    }

    @Test
    void shouldDetectListAndMapSubKeysAndKeepSuffix() {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("chaos.gateway.jwt.audiences[0]", "chaos-client");
        source.put("chaos.cloud.resilience.services.order-service.call-timeout", "2s");

        List<String> findings = renamed.find(environment(source));

        assertThat(findings).anySatisfy(finding -> assertThat(finding)
                .startsWith("chaos.gateway.jwt.audiences[0] → spring.security.oauth2.resourceserver.jwt.audiences[0]"));
        assertThat(findings).anySatisfy(finding -> assertThat(finding)
                .startsWith("chaos.cloud.resilience.services.order-service.call-timeout → "
                        + "chaos.resilience.services.order-service.call-timeout"));
    }

    @Test
    void shouldDescribeRemovedAndReformattedKeys() {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("chaos.web.reactive.enabled", "true");
        source.put("chaos.authorization.rate-limit.login.per-ip.limit", "10");
        source.put("chaos.authorization.production-safety.allow-generated-jwk", "true");
        source.put("chaos.web.reactive.unknown-flag", "true");

        List<String> findings = renamed.find(environment(source));

        assertThat(findings).hasSize(4);
        assertThat(findings).anySatisfy(finding -> assertThat(finding)
                .startsWith("chaos.web.reactive.enabled → 已删除"));
        assertThat(findings).anySatisfy(finding -> assertThat(finding)
                .contains("→ chaos.authorization.rate-limit.login.per-ip（limit 与 window 合并为一行"));
        assertThat(findings).anySatisfy(finding -> assertThat(finding)
                .contains("→ chaos.production-safety.allowed-unsafe-defaults（值为 true 时在列表中加入 generated-jwk）"));
        assertThat(findings).anySatisfy(finding -> assertThat(finding)
                .startsWith("chaos.web.reactive.unknown-flag → 已删除：chaos.web.reactive.*"));
    }

    @Test
    void shouldRedirectAuthorizationJwtStoreKeysToJwk() {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("chaos.authorization.jwt.store-type", "redis");
        source.put("chaos.authorization.jwk.store-type", "redis");

        List<String> findings = renamed.find(environment(source));

        assertThat(findings).singleElement().asString()
                .startsWith("chaos.authorization.jwt.store-type → chaos.authorization.jwk.store-type");
    }

    @Test
    void shouldIgnoreNewKeysThatShareOldPrefixes() {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("chaos.web.xss-enabled", "true");
        source.put("chaos.security.token.jwt.clock-skew", "30s");
        source.put("chaos.gateway.resilience.rules.order.call-timeout", "2s");
        source.put("chaos.tenant.filter.enabled", "true");
        source.put("chaos.authorization.rate-limit.login.per-ip", "10/1m");

        assertThatCode(() -> renamed.check(environment(source))).doesNotThrowAnyException();
    }

    @Test
    void shouldFailStartupWithDiagnosticListingEveryOldKey() {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("chaos.gateway.jwt.jwk-set-uri", "http://auth/oauth2/jwks");
        source.put("chaos.tenant.servlet-filter.enabled", "true");

        assertThatThrownBy(() -> renamed.check(environment(source)))
                .isInstanceOf(ChaosDiagnosticException.class)
                .hasMessageContaining("检测到 2 个")
                .hasMessageContaining("chaos.gateway.jwt.jwk-set-uri → spring.security.oauth2.resourceserver.jwt.jwk-set-uri")
                .hasMessageContaining("chaos.tenant.servlet-filter.enabled → chaos.tenant.filter.enabled")
                .hasMessageContaining("scripts/migrate-config.py");
    }

    @Test
    void autoConfigurationShouldRejectOldKeysAtStartup() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ChaosDiagnosticsAutoConfiguration.class))
                .withPropertyValues("chaos.gateway.request-timing-enabled=false")
                .run(context -> assertThat(context).getFailure()
                        .isInstanceOf(ChaosDiagnosticException.class)
                        .hasMessageContaining("chaos.gateway.request-timing-enabled → chaos.web.request-timing-enabled"));
    }

    @Test
    void mappingFileShouldOnlyContainWellFormedTargets() throws Exception {
        try (InputStream input = getClass().getClassLoader().getResourceAsStream(ChaosRenamedProperties.RESOURCE)) {
            assertThat(input).isNotNull();
            BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
            List<String> lines = reader.lines()
                    .map(String::trim)
                    .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                    .toList();
            assertThat(lines).allSatisfy(line -> {
                String target = line.substring(line.indexOf('=') + 1);
                assertThat(target).matches("-.+|(chaos|spring|management)\\.[a-z0-9.\\-]+(#quota-(limit|window)|\\[\\+[a-z\\-]+])?");
            });
        }
        assertThat(renamed.size()).isGreaterThan(150);
    }

    private static StandardEnvironment environment(Map<String, Object> properties) {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("test", properties));
        ConfigurationPropertySources.attach(environment);
        return environment;
    }
}
