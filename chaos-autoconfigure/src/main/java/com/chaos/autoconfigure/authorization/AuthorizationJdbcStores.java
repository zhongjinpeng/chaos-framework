package com.chaos.autoconfigure.authorization;

import com.chaos.authorization.core.ChaosAuthorizationProperties;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import java.util.List;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.security.oauth2.server.authorization.JdbcOAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.JdbcOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.client.JdbcRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.util.ClassUtils;

/**
 * 授权服务器 JDBC 存储的创建入口。
 *
 * <p>spring-jdbc 是 chaos-autoconfigure 的可选依赖，引用 {@link JdbcOperations} 的代码集中在本类，原因同
 * {@link AuthorizationRedisStores}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
final class AuthorizationJdbcStores {

    private AuthorizationJdbcStores() {
    }

    static boolean isPresent(ClassLoader classLoader) {
        return ClassUtils.isPresent("org.springframework.jdbc.core.JdbcOperations", classLoader);
    }

    static RegisteredClientRepository registeredClientRepository(BeanFactory beanFactory) {
        ChaosAuthorizationProperties properties = beanFactory
                .getBeanProvider(ChaosAuthorizationProperties.class)
                .getIfAvailable();
        return registeredClientRepository(beanFactory, properties);
    }

    static RegisteredClientRepository registeredClientRepository(
            BeanFactory beanFactory,
            ChaosAuthorizationProperties properties) {
        JdbcRegisteredClientRepository repository =
                new JdbcRegisteredClientRepository(requireJdbcOperations(beanFactory, "JDBC client store mode"));
        if (properties != null && !properties.getClient().getRegistrations().isEmpty()) {
            List<RegisteredClient> configured = AuthorizationRegisteredClients.configured(properties);
            for (RegisteredClient client : configured) {
                if (repository.findByClientId(client.getClientId()) == null
                        && repository.findById(client.getId()) == null) {
                    repository.save(client);
                }
            }
        }
        return repository;
    }

    static OAuth2AuthorizationService authorizationService(
            BeanFactory beanFactory,
            RegisteredClientRepository registeredClientRepository) {
        return new JdbcOAuth2AuthorizationService(
                requireJdbcOperations(beanFactory, "JDBC authorization mode"), registeredClientRepository);
    }

    static OAuth2AuthorizationConsentService authorizationConsentService(
            BeanFactory beanFactory,
            RegisteredClientRepository registeredClientRepository) {
        return new JdbcOAuth2AuthorizationConsentService(
                requireJdbcOperations(beanFactory, "JDBC authorization consent mode"), registeredClientRepository);
    }

    private static JdbcOperations requireJdbcOperations(BeanFactory beanFactory, String mode) {
        JdbcOperations jdbcOperations = beanFactory.getBeanProvider(JdbcOperations.class).getIfAvailable();
        if (jdbcOperations == null) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "授权服务器 " + mode + " 缺少 JdbcOperations",
                    mode + " requires a JdbcOperations bean（已配置 chaos.authorization.client.store-type=jdbc 或 consent.store-type=jdbc）",
                    "引入 spring-boot-starter-jdbc 并配置 spring.datasource.*，或调整 chaos.authorization.client.store-type"));
        }
        return jdbcOperations;
    }
}
