package com.chaos.autoconfigure.support;

import com.chaos.core.constant.ProductionProfiles;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;

/**
 * 生产环境安全检查：识别危险的 Noop/InMemory 兜底实现。
 *
 * <p>默认 fail-fast：生产模式下发现危险实现时抛出 {@link IllegalStateException} 阻断启动。
 * 原实现只输出 WARN 日志，生产环境遗漏配置时（例如没有 Redis 导致回退到本地限流、Noop JWT 撤销）
 * 服务仍会带着安全缺陷上线，与文档"启动时拒绝"的承诺不符。</p>
 *
 * <p>配置项（前缀 {@code chaos.production-safety}）：</p>
 * <ul>
 *     <li>{@code enabled}：总开关，默认 {@code true}。</li>
 *     <li>{@code production-mode}：显式声明是否为生产模式；未设置时按 profile 判断。</li>
 *     <li>{@code profiles}：视为生产的 profile 列表，默认 {@code prod,production,prd}。</li>
 *     <li>{@code non-production-profiles}：视为开发、测试的 profile 列表，默认
 *     {@code dev,development,local,test,testing,ci,it,integration-test,default}。激活了 profile 但既不在生产列表
 *     也不在本列表（如 {@code online}、{@code release}、{@code live}）时按生产对待。</li>
 *     <li>{@code require-explicit-environment}：没有激活任何 profile 时是否按生产对待，默认 {@code false}
 *     （此时启动报告给出显著提示）。</li>
 *     <li>{@code fail-fast}：发现问题时是否阻断启动，默认 {@code true}；设为 {@code false} 时只告警。</li>
 *     <li>{@code allow-unsafe-defaults}：迁移期逃生开关，默认 {@code false}；为 {@code true} 时放行全部不安全实现。</li>
 *     <li>{@code allowed-unsafe-defaults}：按名称逐项放行的不安全实现列表，名称为实现类简单类名的 kebab-case
 *     （如 {@code in-memory-rate-limiter}、{@code noop-jwt-revocation-service}），授权服务器另有
 *     {@code generated-jwk}、{@code localhost-issuer} 等专属名称。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ProductionSafety {

    private static final Logger LOGGER = LoggerFactory.getLogger(ProductionSafety.class);

    private static final String ENABLED_PROPERTY = "chaos.production-safety.enabled";
    private static final String PRODUCTION_MODE_PROPERTY = "chaos.production-safety.production-mode";
    private static final String ALLOW_UNSAFE_DEFAULTS_PROPERTY = "chaos.production-safety.allow-unsafe-defaults";
    private static final String FAIL_FAST_PROPERTY = "chaos.production-safety.fail-fast";
    private static final String PROFILES_PROPERTY = "chaos.production-safety.profiles";
    private static final String NON_PRODUCTION_PROFILES_PROPERTY = "chaos.production-safety.non-production-profiles";
    private static final String REQUIRE_EXPLICIT_ENVIRONMENT_PROPERTY =
            "chaos.production-safety.require-explicit-environment";
    private static final String ALLOWED_UNSAFE_DEFAULTS_PROPERTY = "chaos.production-safety.allowed-unsafe-defaults";

    private ProductionSafety() {
    }

    /**
     * 判断当前环境是否需要执行生产安全检查。
     */
    public static boolean isProductionEnvironment(Environment environment) {
        return isEnabled(environment) && isProductionMode(environment) && !allowUnsafeDefaults(environment);
    }

    /**
     * 是否在发现问题时阻断启动。
     */
    public static boolean isFailFast(Environment environment) {
        return environment.getProperty(FAIL_FAST_PROPERTY, Boolean.class, true);
    }

    /**
     * 检查容器中是否存在危险默认实现，按 fail-fast 配置阻断启动或输出告警。
     *
     * @param environment Spring 环境
     * @param beanFactory Bean 工厂
     * @param unsafeBeanClasses 危险实现类全限定名到提示信息的映射
     */
    public static void checkUnsafeDefaultBeans(
            Environment environment,
            ConfigurableListableBeanFactory beanFactory,
            Map<String, String> unsafeBeanClasses) {
        if (!isProductionEnvironment(environment)) {
            return;
        }
        List<String> violations = unsafeBeanClasses.entrySet().stream()
                .map(entry -> describeViolation(beanFactory, entry.getKey(), entry.getValue()))
                .filter(violation -> violation != null)
                .toList();
        report(environment, violations);
    }

    /**
     * 历史方法名，行为与 {@link #checkUnsafeDefaultBeans} 一致（默认 fail-fast，名字叫 warn 实际会阻断启动）。
     *
     * @deprecated 名字与行为不符，请改用 {@link #checkUnsafeDefaultBeans}；
     *             只需告警时配置 {@code chaos.production-safety.fail-fast=false}。
     */
    @Deprecated(since = "4.4.0")
    public static void warnUnsafeDefaultBeans(
            Environment environment,
            ConfigurableListableBeanFactory beanFactory,
            Map<String, String> unsafeBeanClasses) {
        checkUnsafeDefaultBeans(environment, beanFactory, unsafeBeanClasses);
    }

    /**
     * 与 {@link #checkUnsafeDefaultBeans} 一致。
     *
     * @deprecated 同义方法，请改用 {@link #checkUnsafeDefaultBeans}。
     */
    @Deprecated(since = "4.4.0")
    public static void rejectUnsafeDefaultBeans(
            Environment environment,
            ConfigurableListableBeanFactory beanFactory,
            Map<String, String> unsafeBeanClasses) {
        checkUnsafeDefaultBeans(environment, beanFactory, unsafeBeanClasses);
    }

    /**
     * 统一输出检查结果。
     *
     * @param environment Spring 环境
     * @param violations 违规描述
     * @throws IllegalStateException fail-fast 模式下存在违规时抛出
     */
    public static void report(Environment environment, List<String> violations) {
        if (violations == null || violations.isEmpty()) {
            return;
        }
        ChaosDiagnostic diagnostic = diagnostic(violations);
        if (isFailFast(environment)) {
            throw new ChaosDiagnosticException(diagnostic);
        }
        LOGGER.warn(diagnostic.format());
    }

    /**
     * 构造生产安全检查的可操作诊断信息。
     *
     * @param violations 每一项违规描述（应包含替换建议和 Bean 名称）
     */
    public static ChaosDiagnostic diagnostic(List<String> violations) {
        return new ChaosDiagnostic(
                "生产安全检查未通过，存在 " + violations.size() + " 个只适用于开发环境的实现或配置",
                violations,
                List.of(
                        "按上面每一项的具体建议替换生产实现；限流、幂等和 JWT 撤销场景可引入 chaos-redis-starter "
                                + "并配置 spring.data.redis.*",
                        "确认当前确实是生产环境：生产 profile 由 chaos.production-safety.profiles 决定（默认 prod,production,prd）；"
                                + "激活的 profile 不在 chaos.production-safety.non-production-profiles"
                                + "（默认 dev,development,local,test,testing,ci,it,integration-test,default）中时也按生产对待；"
                                + "也可以用 chaos.production-safety.production-mode 显式声明",
                        "迁移期确需临时放行：chaos.production-safety.fail-fast=false（只告警）"
                                + "、chaos.production-safety.allowed-unsafe-defaults 按名称逐项放行（名称见每一项提示），"
                                + "或 chaos.production-safety.allow-unsafe-defaults=true（全部放行）"));
    }

    /**
     * 为容器中存在的危险实现生成带 Bean 名称的违规描述；不存在时返回 {@code null}。
     */
    static String describeViolation(ConfigurableListableBeanFactory beanFactory, String className, String message) {
        Class<?> type = resolveClass(beanFactory, className);
        if (type == null || isAllowed(beanFactory, type)) {
            return null;
        }
        String[] beanNames = beanFactory.getBeanNamesForType(type, true, false);
        return beanNames.length == 0 ? null : withAllowName(withBeanNames(message, beanNames), type);
    }

    /**
     * 在违规描述后追加 Bean 名称，便于定位是哪个配置注册了危险实现。
     */
    public static String withBeanNames(String message, String[] beanNames) {
        return message + "（Bean：" + String.join(", ", beanNames) + "）";
    }

    /**
     * 在违规描述后追加 {@code allowed-unsafe-defaults} 放行名称。
     */
    public static String withAllowName(String message, Class<?> type) {
        return message + "（放行名称：" + unsafeDefaultName(type) + "）";
    }

    /**
     * 当前环境是否被识别为生产模式（不考虑总开关与逃生开关），供启动报告展示。
     */
    public static boolean isProductionMode(Environment environment) {
        Boolean explicitMode = environment.getProperty(PRODUCTION_MODE_PROPERTY, Boolean.class);
        return explicitMode == null ? isProductionProfile(environment) : explicitMode;
    }

    /**
     * 是否开启了迁移期逃生开关 {@code chaos.production-safety.allow-unsafe-defaults}。
     */
    public static boolean isUnsafeDefaultsAllowed(Environment environment) {
        return allowUnsafeDefaults(environment);
    }

    /**
     * 不安全实现在 {@code chaos.production-safety.allowed-unsafe-defaults} 中使用的名称：简单类名转 kebab-case，
     * 例如 {@code InMemoryRateLimiter} → {@code in-memory-rate-limiter}。
     *
     * @param type 不安全实现类型
     * @return 放行名称
     */
    public static String unsafeDefaultName(Class<?> type) {
        String simpleName = type.getSimpleName();
        StringBuilder name = new StringBuilder(simpleName.length() + 8);
        for (int i = 0; i < simpleName.length(); i++) {
            char current = simpleName.charAt(i);
            if (Character.isUpperCase(current)) {
                boolean previousLower = i > 0 && !Character.isUpperCase(simpleName.charAt(i - 1));
                boolean nextLower = i + 1 < simpleName.length() && Character.isLowerCase(simpleName.charAt(i + 1));
                boolean previousUpper = i > 0 && Character.isUpperCase(simpleName.charAt(i - 1));
                if (i > 0 && (previousLower || (previousUpper && nextLower))) {
                    name.append('-');
                }
                name.append(Character.toLowerCase(current));
            } else {
                name.append(current);
            }
        }
        return name.toString();
    }

    /**
     * 名称是否列入 {@code chaos.production-safety.allowed-unsafe-defaults}（或开启了全部放行）。
     *
     * @param environment Spring 环境
     * @param name 放行名称（kebab-case，大小写不敏感）
     * @return 是否放行
     */
    public static boolean isAllowed(Environment environment, String name) {
        if (allowUnsafeDefaults(environment)) {
            return true;
        }
        String normalized = name.trim().toLowerCase(Locale.ROOT);
        return allowedUnsafeDefaults(environment).contains(normalized);
    }

    /**
     * 当前配置放行的不安全实现名称（已归一化为小写并去空白）。
     *
     * @param environment Spring 环境
     * @return 放行名称集合
     */
    public static Set<String> allowedUnsafeDefaults(Environment environment) {
        List<String> configured = Binder.get(environment)
                .bind(ALLOWED_UNSAFE_DEFAULTS_PROPERTY, Bindable.listOf(String.class))
                .orElseGet(List::of);
        Set<String> result = new LinkedHashSet<>();
        for (String value : configured) {
            if (value != null && !value.isBlank()) {
                result.add(value.trim().toLowerCase(Locale.ROOT));
            }
        }
        return result;
    }

    static boolean isAllowed(ConfigurableListableBeanFactory beanFactory, Class<?> type) {
        Environment environment = beanFactory.containsBean("environment")
                ? beanFactory.getBean("environment", Environment.class)
                : null;
        return environment != null && isAllowed(environment, unsafeDefaultName(type));
    }

    private static boolean isEnabled(Environment environment) {
        return environment.getProperty(ENABLED_PROPERTY, Boolean.class, true);
    }

    private static boolean allowUnsafeDefaults(Environment environment) {
        return environment.getProperty(ALLOW_UNSAFE_DEFAULTS_PROPERTY, Boolean.class, false);
    }

    private static boolean isProductionProfile(Environment environment) {
        String[] productionProfiles = environment.getProperty(
                PROFILES_PROPERTY, String[].class, ProductionProfiles.defaultsArray());
        String[] nonProductionProfiles = environment.getProperty(
                NON_PRODUCTION_PROFILES_PROPERTY, String[].class,
                ProductionProfiles.NON_PRODUCTION_DEFAULTS.toArray(String[]::new));
        return ProductionProfiles.isProduction(
                environment.getActiveProfiles(),
                Arrays.asList(productionProfiles),
                Arrays.asList(nonProductionProfiles),
                environment.getProperty(REQUIRE_EXPLICIT_ENVIRONMENT_PROPERTY, Boolean.class, false));
    }

    /**
     * 当前环境是否“未标记”：没有激活任何 profile，也没有用 {@code production-mode} 显式声明。
     *
     * <p>未标记的环境默认按非生产运行（框架约定 {@code application.yml} 是开发配置），启动报告会给出显著提示；
     * 设置 {@code chaos.production-safety.require-explicit-environment=true} 后按生产对待。</p>
     *
     * @param environment Spring 环境
     * @return 未标记时返回 {@code true}
     * @since 4.4.0
     */
    public static boolean isUnmarkedEnvironment(Environment environment) {
        return environment.getProperty(PRODUCTION_MODE_PROPERTY, Boolean.class) == null
                && environment.getActiveProfiles().length == 0;
    }

    /**
     * 未标记环境按非生产运行时输出一次显著告警，避免忘记激活生产 profile 的部署静默跳过全部检查。
     *
     * @param environment Spring 环境
     * @since 4.4.0
     */
    public static void warnIfUnmarkedEnvironment(Environment environment) {
        if (isEnabled(environment) && isUnmarkedEnvironment(environment) && !isProductionMode(environment)) {
            LOGGER.warn("\n==================== CHAOS 生产安全检查未执行 ====================\n"
                    + "没有激活任何 Spring profile，也没有设置 chaos.production-safety.production-mode，当前按【非生产模式】运行：\n"
                    + "InMemory / Noop 兜底实现和危险开关不会被拦截。\n"
                    + "生产部署请激活生产 profile（默认 prod / production / prd），或设置 chaos.production-safety.production-mode=true；\n"
                    + "希望未标记环境一律按生产对待：chaos.production-safety.require-explicit-environment=true。\n"
                    + "==================================================================");
        }
    }

    /**
     * 生产模式下会让隔离或撤销失效的危险开关。
     *
     * <p>与危险 Bean 不同，这些是合法但危险的配置取值：缺少租户时放行 SQL、数据权限为空时放行、租户状态未知时放行、
     * 撤销服务故障时放行、关闭租户改写、关闭缓存租户隔离。每一项都可以用括号里的名称在
     * {@code chaos.production-safety.allowed-unsafe-defaults} 中具名放行。</p>
     *
     * @param environment Spring 环境
     * @return 违规描述；非生产模式或没有危险开关时为空
     * @since 4.4.0
     */
    public static List<String> unsafeSwitchViolations(Environment environment) {
        if (!isProductionEnvironment(environment)) {
            return List.of();
        }
        List<String> violations = new java.util.ArrayList<>();
        for (UnsafeSwitch unsafeSwitch : UNSAFE_SWITCHES) {
            String value = environment.getProperty(unsafeSwitch.property());
            if (value != null && unsafeSwitch.unsafeValue().equalsIgnoreCase(value.trim())
                    && !isAllowed(environment, unsafeSwitch.allowName())) {
                violations.add(unsafeSwitch.property() + "=" + value.trim() + "：" + unsafeSwitch.message()
                        + "（放行名称：" + unsafeSwitch.allowName() + "）");
            }
        }
        return violations;
    }

    private record UnsafeSwitch(String property, String unsafeValue, String allowName, String message) {
    }

    private static final List<UnsafeSwitch> UNSAFE_SWITCHES = List.of(
            new UnsafeSwitch("chaos.mybatis.tenant.missing-tenant-behavior", "IGNORE", "mybatis-missing-tenant-ignore",
                    "缺少租户上下文的 SQL 会不带租户条件执行（全表读写），生产应保持 DENY"),
            new UnsafeSwitch("chaos.mybatis.data-scope.empty-condition-behavior", "IGNORE",
                    "mybatis-empty-data-scope-ignore",
                    "数据权限条件为空时放行全部数据，生产应保持 DENY"),
            new UnsafeSwitch("chaos.mybatis.tenant.enabled", "false", "mybatis-tenant-disabled",
                    "关闭了多租户 SQL 改写，所有表不再按租户隔离；单租户部署请具名放行"),
            new UnsafeSwitch("chaos.tenant.fail-closed", "false", "tenant-fail-open",
                    "租户状态未知或状态服务故障时放行请求，停用的租户可以继续访问"),
            new UnsafeSwitch("chaos.security.token.jwt.revocation-fail-open", "true", "jwt-revocation-fail-open",
                    "撤销服务故障时放行，已登出或被踢下线的 token 可以继续使用"),
            new UnsafeSwitch("chaos.redis.tenant-isolation-enabled", "false", "redis-tenant-isolation-disabled",
                    "缓存 key 不再带租户段，不同租户会读到彼此的缓存；单租户部署请具名放行"));

    private static Class<?> resolveClass(ConfigurableListableBeanFactory beanFactory, String className) {
        try {
            ClassLoader classLoader = beanFactory.getBeanClassLoader();
            return Class.forName(className, false, classLoader == null ? ProductionSafety.class.getClassLoader() : classLoader);
        } catch (ClassNotFoundException ex) {
            return null;
        }
    }
}
