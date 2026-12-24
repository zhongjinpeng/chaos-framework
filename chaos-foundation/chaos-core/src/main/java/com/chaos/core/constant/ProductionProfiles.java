package com.chaos.core.constant;

import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 默认被视为生产环境的 Spring profile。
 *
 * <p>全局生产安全检查（{@code chaos.production-safety.profiles}）与授权服务器生产安全检查
 * （{@code chaos.production-safety.profiles}）必须使用同一份默认值：
 * 两处曾经不一致（后者缺少 {@code prd}），导致以 {@code prd} 启动的授权服务器绕过了默认密钥、临时 JWK 等检查。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ProductionProfiles {

    /**
     * 默认生产 profile 列表。
     */
    public static final List<String> DEFAULTS = List.of("prod", "production", "prd");

    /**
     * 默认被视为非生产（开发、测试）环境的 profile 列表。
     *
     * <p>激活的 profile 既不在生产列表、也不在本列表时（例如 {@code online}、{@code release}、{@code live}、
     * {@code staging}），按生产对待：宁可多做一次检查，也不让改了名字的生产环境静默跳过全部安全检查。</p>
     *
     * @since 4.4.0
     */
    public static final List<String> NON_PRODUCTION_DEFAULTS = List.of(
            "dev", "development", "local", "test", "testing", "ci", "it", "integration-test", "default");

    private ProductionProfiles() {
    }

    /**
     * 按激活的 profile 判断是否为生产模式。
     *
     * <ol>
     *     <li>生产列表为空：调用方显式关闭了按 profile 识别，返回 {@code false}；</li>
     *     <li>任一激活 profile 在生产列表中：生产；</li>
     *     <li>没有激活任何 profile：由 {@code unmarkedIsProduction} 决定；</li>
     *     <li>任一激活 profile 在非生产列表中：非生产；</li>
     *     <li>其余（全部是无法识别的 profile）：生产。</li>
     * </ol>
     *
     * @param activeProfiles 激活的 profile
     * @param productionProfiles 视为生产的 profile
     * @param nonProductionProfiles 视为开发、测试的 profile
     * @param unmarkedIsProduction 没有激活任何 profile 时是否按生产对待
     * @return 是否按生产模式执行安全检查
     * @since 4.4.0
     */
    public static boolean isProduction(
            String[] activeProfiles,
            Collection<String> productionProfiles,
            Collection<String> nonProductionProfiles,
            boolean unmarkedIsProduction) {
        Set<String> production = normalize(productionProfiles);
        if (production.isEmpty()) {
            return false;
        }
        Set<String> active = normalize(activeProfiles == null ? List.of() : Arrays.asList(activeProfiles));
        if (active.stream().anyMatch(production::contains)) {
            return true;
        }
        if (active.isEmpty()) {
            return unmarkedIsProduction;
        }
        Set<String> nonProduction = normalize(nonProductionProfiles);
        return active.stream().noneMatch(nonProduction::contains);
    }

    private static Set<String> normalize(Collection<String> profiles) {
        Set<String> result = new LinkedHashSet<>();
        if (profiles != null) {
            for (String profile : profiles) {
                if (profile != null && !profile.isBlank()) {
                    result.add(profile.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        return result;
    }

    /**
     * 以数组形式返回默认生产 profile，每次返回新数组，调用方可以安全修改。
     */
    public static String[] defaultsArray() {
        return DEFAULTS.toArray(String[]::new);
    }
}
