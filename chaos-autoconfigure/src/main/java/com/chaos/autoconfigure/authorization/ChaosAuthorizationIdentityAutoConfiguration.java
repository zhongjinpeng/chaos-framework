package com.chaos.autoconfigure.authorization;

import com.chaos.authorization.captcha.CaptchaService;
import com.chaos.authorization.core.ChaosAuthorizationUserService;
import com.chaos.authorization.external.DingTalkIdentityProvider;
import com.chaos.authorization.external.ExternalGrantAuthenticationHandler;
import com.chaos.authorization.external.ExternalIdentityProvider;
import com.chaos.authorization.external.ExternalLoginProperties;
import com.chaos.authorization.external.LdapIdentityProvider;
import com.chaos.authorization.external.WebOAuthIdentityProvider;
import com.chaos.authorization.external.WeComIdentityProvider;
import com.chaos.authorization.mfa.InMemoryMfaChallengeStore;
import com.chaos.authorization.mfa.MfaChallengeStore;
import com.chaos.authorization.mfa.MfaGrantAuthenticationHandler;
import com.chaos.authorization.mfa.MfaLoginGate;
import com.chaos.authorization.mfa.MfaProperties;
import com.chaos.authorization.mfa.SecondFactor;
import com.chaos.authorization.mfa.SecondFactorPolicy;
import com.chaos.authorization.mfa.TotpSecondFactor;
import com.chaos.authorization.mfa.TotpSecretSource;
import com.chaos.authorization.password.LoginFailureLimiter;
import com.chaos.autoconfigure.support.ProductionSafety;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.security.config.annotation.web.configurers.oauth2.server.authorization.OAuth2AuthorizationServerConfigurer;
import org.springframework.util.ClassUtils;

/**
 * 授权服务器的两步验证与外部身份源。两者都默认关闭，不影响已有登录方式。
 *
 * @author Michael
 * @since 4.4.0
 */
@AutoConfiguration(before = ChaosAuthorizationAutoConfiguration.class)
@ConditionalOnClass(value = OAuth2AuthorizationServerConfigurer.class,
        name = "com.chaos.authorization.mfa.MfaLoginGate")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties({MfaProperties.class, ExternalLoginProperties.class})
public class ChaosAuthorizationIdentityAutoConfiguration {

    private static ChaosDiagnosticException invalid(String problem, String cause, String fix) {
        return new ChaosDiagnosticException(ChaosDiagnostic.of(problem, cause, fix));
    }

    /**
     * 外部身份登录。没有配置或注册身份源时该登录方式返回 {@code invalid_request}。
     */
    @Bean
    @ConditionalOnMissingBean
    public ExternalGrantAuthenticationHandler externalGrantAuthenticationHandler(
            ExternalLoginProperties properties,
            ObjectProvider<ExternalIdentityProvider> customProviders,
            ChaosAuthorizationUserService userService,
            ObjectProvider<CaptchaService> captchaService,
            ObjectProvider<LoginFailureLimiter> failureLimiter,
            ObjectProvider<Clock> clock,
            Environment environment) {
        List<ExternalIdentityProvider> providers = new ArrayList<>(customProviders.orderedStream().toList());
        List<String> insecure = new ArrayList<>();
        properties.getProviders().forEach((name, config) -> {
            try {
                providers.add(createProvider(name, config, clock.getIfAvailable(Clock::systemUTC)));
            } catch (IllegalArgumentException | NullPointerException e) {
                throw invalid("chaos.authorization.external.providers." + name + " 配置无效", e.getMessage(),
                        "检查该身份源的地址与凭证配置");
            }
            if (config.getType() == ExternalLoginProperties.Type.LDAP
                    && "ldap".equals(config.getLdap().getUrl().getScheme())) {
                insecure.add("chaos-authorization: 身份源 " + name + " 通过明文 LDAP 传输用户密码，请改用 ldaps://");
            }
        });
        if (!insecure.isEmpty() && ProductionSafety.isProductionEnvironment(environment)) {
            ProductionSafety.report(environment, insecure);
        }
        if (!providers.isEmpty() && !supportsExternalLogin(userService)) {
            throw invalid("配置了外部身份源，但 ChaosAuthorizationUserService 没有实现 loadByExternalIdentity",
                    ClassUtils.getUserClass(userService).getName() + " 使用了默认实现（不支持外部登录）",
                    "在 ChaosAuthorizationUserService 实现中覆盖 loadByExternalIdentity(tenant, identity)，"
                            + "按租户、身份源与 subject 查找账号绑定");
        }
        try {
            return new ExternalGrantAuthenticationHandler(providers, userService, captchaService.getIfAvailable(),
                    failureLimiter.getIfAvailable());
        } catch (IllegalArgumentException e) {
            throw invalid("外部身份源名称重复", e.getMessage(), "修改 chaos.authorization.external.providers 下的名称");
        }
    }

    private static ExternalIdentityProvider createProvider(String name, ExternalLoginProperties.Provider config,
                                                           Clock clock) {
        ExternalLoginProperties.Ldap ldap = config.getLdap();
        return switch (config.getType()) {
            case LDAP -> new LdapIdentityProvider(new LdapIdentityProvider.Options(name, config.getTenant(),
                    ldap.getUrl(), ldap.getBindDn(), ldap.getBindPassword(), ldap.getBaseDn(), ldap.getUserFilter(),
                    ldap.getSubjectAttribute(), ldap.getDisplayNameAttribute(), ldap.getMobileAttribute(),
                    ldap.getEmailAttribute(), config.getConnectTimeout(), config.getReadTimeout()));
            case WECOM -> new WeComIdentityProvider(name, config.getTenant(), config.getBaseUrl(),
                    config.getClientId(), config.getClientSecret(), config.getConnectTimeout(),
                    config.getReadTimeout(), clock);
            case WECHAT, FEISHU -> new WebOAuthIdentityProvider(name, config);
            case DINGTALK -> new DingTalkIdentityProvider(name, config.getTenant(), config.getBaseUrl(),
                    config.getClientId(), config.getClientSecret(), config.getConnectTimeout(),
                    config.getReadTimeout());
        };
    }

    private static boolean supportsExternalLogin(ChaosAuthorizationUserService userService) {
        for (java.lang.reflect.Method method : ClassUtils.getUserClass(userService).getMethods()) {
            if (method.getName().equals("loadByExternalIdentity")
                    && method.getDeclaringClass() != ChaosAuthorizationUserService.class) {
                return true;
            }
        }
        return false;
    }

    /**
     * 两步验证。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = "chaos.authorization.mfa", name = "enabled", havingValue = "true")
    static class MfaConfiguration {

        @Bean
        @ConditionalOnMissingBean
        MfaChallengeStore mfaChallengeStore(MfaProperties properties, BeanFactory beanFactory,
                                            ObjectProvider<Clock> clock) {
            if (AuthorizationRedisStores.isPresent(ChaosAuthorizationIdentityAutoConfiguration.class.getClassLoader())
                    && AuthorizationRedisStores.hasStringRedisTemplate(beanFactory)) {
                return AuthorizationRedisStores.mfaChallengeStore(beanFactory, properties.getRedisKeyPrefix());
            }
            return new InMemoryMfaChallengeStore(clock.getIfAvailable(Clock::systemUTC));
        }

        @Bean
        @ConditionalOnMissingBean
        SecondFactorPolicy secondFactorPolicy(MfaProperties properties) {
            Set<String> grantTypes = Set.copyOf(properties.getGrantTypes());
            return (user, grantType, clientId) -> grantTypes.contains(grantType)
                    ? SecondFactorPolicy.Decision.WHEN_ENROLLED : SecondFactorPolicy.Decision.SKIP;
        }

        @Bean
        @ConditionalOnMissingBean
        MfaLoginGate mfaLoginGate(MfaProperties properties, ObjectProvider<SecondFactor> factors,
                                  ObjectProvider<TotpSecretSource> totpSecretSource, SecondFactorPolicy policy,
                                  MfaChallengeStore store, ObjectProvider<LoginFailureLimiter> failureLimiter,
                                  ObjectProvider<Clock> clock) {
            Clock effectiveClock = clock.getIfAvailable(Clock::systemUTC);
            List<SecondFactor> available = new ArrayList<>(factors.orderedStream().toList());
            totpSecretSource.ifAvailable(source ->
                    available.add(new TotpSecondFactor(source, store, effectiveClock)));
            if (available.isEmpty()) {
                throw invalid("chaos.authorization.mfa.enabled=true 但没有可用的第二验证因子",
                        "容器中没有 TotpSecretSource 或 SecondFactor Bean，两步验证不会生效",
                        "实现 TotpSecretSource 返回用户的动态口令密钥，或关闭 chaos.authorization.mfa.enabled");
            }
            return new MfaLoginGate(available, policy, store, failureLimiter.getIfAvailable(), properties.getTtl(),
                    properties.getMaxAttempts(), effectiveClock);
        }

        @Bean
        @ConditionalOnMissingBean
        MfaGrantAuthenticationHandler mfaGrantAuthenticationHandler(MfaLoginGate gate,
                                                                    ChaosAuthorizationUserService userService) {
            return new MfaGrantAuthenticationHandler(gate, userService);
        }

        /**
         * 生产环境禁止使用进程内状态：换一个实例即可重复使用口令并重置尝试次数。
         */
        @Bean
        SmartInitializingSingleton mfaProductionSafetyVerifier(Environment environment,
                                                               ConfigurableListableBeanFactory beanFactory) {
            return () -> {
                if (ProductionSafety.isProductionEnvironment(environment)) {
                    ProductionSafety.checkUnsafeDefaultBeans(environment, beanFactory,
                            Map.of(InMemoryMfaChallengeStore.class.getName(),
                                    "chaos-authorization: 两步验证状态保存在进程内，多实例时口令可被重复使用；"
                                            + "请引入 chaos-redis-starter"));
                }
            };
        }
    }
}
