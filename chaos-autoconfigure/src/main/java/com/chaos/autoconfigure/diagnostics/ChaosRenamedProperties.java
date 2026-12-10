package com.chaos.autoconfigure.diagnostics;

import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.source.ConfigurationProperty;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.ConfigurationPropertySource;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.context.properties.source.IterableConfigurationPropertySource;
import org.springframework.boot.origin.Origin;
import org.springframework.core.env.Environment;

/**
 * 2.0.0 配置精简后的旧配置键检测。
 *
 * <p>改名映射来自 {@value #RESOURCE}。检测基于 Spring Boot 的 {@link ConfigurationPropertyName}，
 * 因此 kebab-case、camelCase、环境变量（如 {@code CHAOS_WEB_REACTIVE_XSSENABLED}）以及列表 / Map 子键
 * （如旧列表键的 {@code audiences[0]} 元素）都会被识别。2.0.0 不再兼容旧键：只要存在任何旧键就阻断启动，
 * 并逐条给出新键或删除说明，避免旧配置静默失效。</p>
 *
 * @author Michael
 * @since 2.0.0
 */
public final class ChaosRenamedProperties {

    /**
     * 映射文件位置（classpath）。
     */
    public static final String RESOURCE = "META-INF/chaos/renamed-properties.properties";

    private static final String QUOTA_LIMIT = "#quota-limit";

    private static final String QUOTA_WINDOW = "#quota-window";

    private final List<Rule> rules;

    private ChaosRenamedProperties(List<Rule> rules) {
        // 最长的旧键优先匹配：映射表里的整组兜底规则只处理没有逐条映射的键
        List<Rule> sorted = new ArrayList<>(rules);
        sorted.sort(Comparator.comparingInt((Rule rule) -> rule.oldName().getNumberOfElements()).reversed());
        this.rules = List.copyOf(sorted);
    }

    /**
     * 从 classpath 加载默认映射。
     */
    public static ChaosRenamedProperties load() {
        ClassLoader classLoader = ChaosRenamedProperties.class.getClassLoader();
        try (InputStream input = classLoader.getResourceAsStream(RESOURCE)) {
            if (input == null) {
                throw new IllegalStateException("Missing " + RESOURCE + " on classpath");
            }
            return parse(input);
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to read " + RESOURCE, ex);
        }
    }

    /**
     * 解析映射文件：每行 {@code 旧键=新键或说明}，{@code #} 开头为注释。
     */
    static ChaosRenamedProperties parse(InputStream input) throws IOException {
        Map<String, String> entries = new LinkedHashMap<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                int separator = trimmed.indexOf('=');
                if (separator <= 0) {
                    throw new IllegalStateException("Invalid line in " + RESOURCE + ": " + line);
                }
                entries.put(trimmed.substring(0, separator).trim(), trimmed.substring(separator + 1).trim());
            }
        }
        List<Rule> rules = new ArrayList<>();
        entries.forEach((oldKey, target) -> rules.add(new Rule(ConfigurationPropertyName.of(oldKey), oldKey, target)));
        return new ChaosRenamedProperties(rules);
    }

    /**
     * 映射条目数（含整组兜底规则）。
     */
    public int size() {
        return rules.size();
    }

    /**
     * 在环境中查找旧键，存在时抛出 {@link ChaosDiagnosticException}。
     *
     * @param environment Spring 环境
     * @throws ChaosDiagnosticException 环境中存在任何旧配置键
     */
    public void check(Environment environment) {
        List<String> findings = find(environment);
        if (findings.isEmpty()) {
            return;
        }
        throw new ChaosDiagnosticException(new ChaosDiagnostic(
                "检测到 " + findings.size() + " 个 chaos 2.0.0 已改名或删除的配置项，旧配置不再生效",
                findings,
                List.of(
                        "按上面每一项改为新配置键（值的写法不变，除非另有说明）",
                        "批量迁移：python3 scripts/migrate-config.py --dry-run <配置文件或目录>，确认后去掉 --dry-run 就地改写",
                        "完整对照表见 docs/upgrade.md 的“1.0.x → 2.0.0 配置迁移”")));
    }

    /**
     * 查找环境中出现的旧键，返回“旧键 → 新键（来源）”描述，已按出现顺序去重。
     */
    public List<String> find(Environment environment) {
        Map<String, String> findings = new LinkedHashMap<>();
        for (ConfigurationPropertySource source : ConfigurationPropertySources.get(environment)) {
            if (!(source instanceof IterableConfigurationPropertySource iterable)) {
                continue;
            }
            iterable.stream().forEach(name -> {
                Rule rule = match(name);
                if (rule != null) {
                    String key = name.toString();
                    findings.putIfAbsent(key, describe(rule, name, origin(source, name)));
                }
            });
        }
        return List.copyOf(findings.values());
    }

    /**
     * 返回命中的映射规则，未命中返回 {@code null}。
     */
    Rule match(ConfigurationPropertyName name) {
        for (Rule rule : rules) {
            if (rule.oldName().equals(name) || rule.oldName().isAncestorOf(name)) {
                return rule;
            }
        }
        return null;
    }

    private static String describe(Rule rule, ConfigurationPropertyName name, String origin) {
        String target = rule.target();
        String suffix = origin == null ? "" : "（" + origin + "）";
        if (target.startsWith("-")) {
            return name + " → " + target.substring(1) + suffix;
        }
        String remainder = remainder(rule.oldName(), name);
        if (target.endsWith(QUOTA_LIMIT) || target.endsWith(QUOTA_WINDOW)) {
            String newKey = target.substring(0, target.indexOf('#'));
            return name + " → " + newKey + "（limit 与 window 合并为一行，例如 10/1m，0 表示不限）" + suffix;
        }
        int append = target.indexOf("[+");
        if (append > 0 && target.endsWith("]")) {
            return name + " → " + target.substring(0, append) + "（值为 true 时在列表中加入 "
                    + target.substring(append + 2, target.length() - 1) + "）" + suffix;
        }
        return name + " → " + target + remainder + suffix;
    }

    /**
     * 子键相对旧键多出来的部分（列表下标或 Map 子键），拼到新键后面。
     */
    private static String remainder(ConfigurationPropertyName oldName, ConfigurationPropertyName name) {
        String full = name.toString();
        String base = oldName.toString();
        return full.length() > base.length() && full.startsWith(base) ? full.substring(base.length()) : "";
    }

    private static String origin(ConfigurationPropertySource source, ConfigurationPropertyName name) {
        ConfigurationProperty property = source.getConfigurationProperty(name);
        Origin origin = property == null ? null : property.getOrigin();
        return origin == null ? null : origin.toString();
    }

    /**
     * 单条映射规则。
     *
     * @param oldName 旧键（规范化名称）
     * @param oldKey 旧键原文
     * @param target 新键、{@code -说明} 或带格式标记的新键
     */
    record Rule(ConfigurationPropertyName oldName, String oldKey, String target) {
    }
}
