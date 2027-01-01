package com.chaos.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * 工程结构与生产安全配置静态体检器（供 {@code chaos doctor} 调用）。
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ProjectDoctor {

    private static final Pattern LOCALHOST_ISSUER = Pattern.compile(
            "(?im)^\\s*(?:[A-Za-z0-9_.-]*issuer(?:-uri)?|jwk-set-uri|introspection-uri)\\s*[:=].*(?:localhost|127\\.0\\.0\\.1)");

    private static final Pattern ALLOW_UNSAFE_DEFAULTS = Pattern.compile(
            "(?im)(?:^\\s*chaos\\.production-safety\\.allow-unsafe-defaults\\s*=\\s*[\"']?true[\"']?\\b"
                    + "|\\ballow-unsafe-defaults\\s*[:=]\\s*[\"']?true[\"']?\\b)");

    private static final Pattern PRODUCTION_SAFETY_FAIL_FAST_DISABLED_PROP = Pattern.compile(
            "(?im)^\\s*chaos\\.(?:authorization\\.)?production-safety\\.fail-fast\\s*[:=]\\s*[\"']?false[\"']?\\b");

    private static final Pattern PRODUCTION_SAFETY_FAIL_FAST_DISABLED_YAML = Pattern.compile(
            "(?ms)^([ \\t]*)production-safety:\\s*\\n(?:\\1[ \\t]+[^\\n]*\\n)*?\\1[ \\t]+fail-fast\\s*:\\s*[\"']?false[\"']?\\b");

    private static final Pattern PLACEHOLDER_BCRYPT_DIGEST = Pattern.compile(
            "(?i)replaceWithRealBcryptDigest|\\{bcrypt\\}\\$2[aby]\\$\\d{2}\\$replace");

    private ProjectDoctor() {
    }

    /**
     * 扫描指定工程目录并返回发现的架构、依赖管理、生产安全隐患与开发规范违规列表（为空表示全部通过）。
     *
     * <p>{@code src/main/java} 下的源码交由 {@link CodeConventionChecker} 检查接口路径、请求方式、GET 参数个数与 SQL 位置。</p>
     *
     * @param projectDir 待扫描工程根目录
     * @return 问题说明列表
     */
    public static List<String> inspect(Path projectDir) {
        List<String> issues = new ArrayList<>();
        if (!Files.isDirectory(projectDir)) {
            issues.add("目标工程目录不存在: " + projectDir);
            return issues;
        }
        Path rootPom = projectDir.resolve("pom.xml");
        if (!Files.isRegularFile(rootPom)) {
            issues.add("缺少根 pom.xml: " + projectDir);
        } else {
            String xml = readQuietly(rootPom);
            if (!xml.contains("chaos-boot-parent")
                    && !xml.contains("chaos-parent")
                    && !xml.contains("chaos-dependencies")) {
                issues.add("pom.xml 未继承 chaos-boot-parent 且未导入 chaos-dependencies BOM");
            }
        }
        try (Stream<Path> walk = Files.walk(projectDir)) {
            for (Path file : walk.filter(Files::isRegularFile)
                    .filter(p -> !isExcluded(projectDir.relativize(p)))
                    .toList()) {
                String name = file.getFileName().toString();
                String normalized = file.toString().replace('\\', '/');
                Path rel = projectDir.relativize(file);
                if ("pom.xml".equals(name)) {
                    inspectPom(file, rel.toString(), file.equals(rootPom), issues);
                }
                if (name.endsWith(".java") && normalized.contains("/src/main/java/")) {
                    issues.addAll(CodeConventionChecker.check(rel.toString(), readQuietly(file)));
                }
                if ("package-info.java".equals(name)) {
                    issues.add("检测到禁止使用的 package-info.java: " + rel);
                }
                if ("spring.factories".equals(name)) {
                    issues.add("检测到过时的 spring.factories（请改用 AutoConfiguration.imports）: " + rel);
                }
                if (isProdConfigFile(name)) {
                    inspectProdConfig(rel.toString(), readQuietly(file), issues);
                }
            }
        } catch (IOException ex) {
            issues.add("扫描工程目录失败: " + ex.getMessage());
        }
        return List.copyOf(issues);
    }

    /** 构建产物，以及以点开头的目录：版本库数据、CI 检出到工程内的其他仓库（如 {@code .framework}）。 */
    private static boolean isExcluded(Path relative) {
        for (Path part : relative) {
            String name = part.toString();
            if ("target".equals(name) || name.startsWith(".")) {
                return true;
            }
        }
        return false;
    }

    private static void inspectPom(Path pomFile, String displayPath, boolean isRootPom, List<String> issues) {
        Element project = parseXmlQuietly(pomFile);
        if (project == null) {
            issues.add("无法解析 Maven POM 文件: " + displayPath);
            return;
        }
        String moduleArtifactId = directChildText(project, "artifactId");
        boolean starterOrAutoconfigure = moduleArtifactId != null
                && (moduleArtifactId.endsWith("-starter") || "chaos-autoconfigure".equals(moduleArtifactId));
        Element dependencies = directChild(project, "dependencies");
        if (dependencies == null) {
            return;
        }
        for (Node node = dependencies.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (!(node instanceof Element dep) || !"dependency".equals(dep.getTagName())) {
                continue;
            }
            String groupId = nullToEmpty(directChildText(dep, "groupId"));
            String artifactId = nullToEmpty(directChildText(dep, "artifactId"));
            String version = directChildText(dep, "version");
            String scope = directChildText(dep, "scope");
            String effectiveScope = (scope == null || scope.isBlank()) ? "compile" : scope;

            if (!starterOrAutoconfigure
                    && ("chaos-autoconfigure".equals(artifactId)
                            || ("com.chaos".equals(groupId) && artifactId.endsWith("-autoconfigure")))) {
                issues.add(displayPath + " 业务模块禁止直接依赖 " + artifactId + "，请改用对应的 *-starter（开发规范 1.4）");
            }
            if ("chaos-test-support".equals(artifactId) && !"test".equals(effectiveScope)) {
                issues.add(displayPath + " chaos-test-support 只能以 test scope 引入，当前为 " + effectiveScope
                        + "（开发规范 1.5）");
            }
            if (version != null && !version.isBlank()) {
                if (isBomManagedDependency(groupId, artifactId)) {
                    issues.add(displayPath + " 依赖 " + groupId + ":" + artifactId
                            + " 的版本已由 BOM 统一管理，禁止重复声明 <version>" + version + "</version>（开发规范 1.2）");
                } else if (!isRootPom && !version.startsWith("${")) {
                    issues.add(displayPath + " 子模块依赖 " + groupId + ":" + artifactId
                            + " 存在硬编码版本号 " + version + "，请统一上收至父工程 dependencyManagement 管理");
                }
            }
        }
    }

    private static boolean isBomManagedDependency(String groupId, String artifactId) {
        if ("com.chaos".equals(groupId) && artifactId.startsWith("chaos-")) {
            return true;
        }
        return groupId.startsWith("org.springframework")
                || groupId.startsWith("io.micrometer")
                || "com.baomidou".equals(groupId)
                || groupId.startsWith("org.redisson")
                || "org.junit.jupiter".equals(groupId)
                || "org.assertj".equals(groupId);
    }

    private static boolean isProdConfigFile(String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("application")) {
            return false;
        }
        if (!(lower.endsWith(".yml") || lower.endsWith(".yaml") || lower.endsWith(".properties"))) {
            return false;
        }
        return lower.contains("-prod") || lower.contains("-production") || lower.contains("-prd");
    }

    private static void inspectProdConfig(String displayPath, String rawContent, List<String> issues) {
        String activeLines = rawContent.lines()
                .filter(line -> !line.trim().startsWith("#"))
                .collect(Collectors.joining("\n"));
        if (ALLOW_UNSAFE_DEFAULTS.matcher(activeLines).find()) {
            issues.add("生产配置文件开启了危险开关 allow-unsafe-defaults=true: " + displayPath);
        }
        if (PRODUCTION_SAFETY_FAIL_FAST_DISABLED_PROP.matcher(activeLines).find()
                || PRODUCTION_SAFETY_FAIL_FAST_DISABLED_YAML.matcher(activeLines).find()) {
            issues.add("生产配置文件关闭了生产安全门禁 chaos.production-safety.fail-fast=false: " + displayPath);
        }
        if ((activeLines.contains("trust-identity-headers: true") || activeLines.contains("trust-identity-headers=true"))
                && !activeLines.contains("trusted-proxies")) {
            issues.add("生产配置文件开启了 trust-identity-headers 但未限制 trusted-proxies: " + displayPath);
        }
        if (activeLines.contains("{noop}")) {
            issues.add("生产配置文件残留明文 {noop} 密钥，请改用 {bcrypt} 并通过 Secret 注入: " + displayPath);
        }
        if (PLACEHOLDER_BCRYPT_DIGEST.matcher(activeLines).find()) {
            issues.add("生产配置文件残留占位 BCrypt 摘要（replaceWithRealBcryptDigest），请通过 Secret 注入真实摘要: " + displayPath);
        }
        if (LOCALHOST_ISSUER.matcher(activeLines).find()) {
            issues.add("生产配置文件残留 localhost/127.0.0.1 认证签发或验签地址: " + displayPath);
        }
    }

    private static Element parseXmlQuietly(Path xmlFile) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(false);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            return factory.newDocumentBuilder().parse(xmlFile.toFile()).getDocumentElement();
        } catch (Exception ex) {
            return null;
        }
    }

    private static Element directChild(Element parent, String tagName) {
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element el && tagName.equals(el.getTagName())) {
                return el;
            }
        }
        return null;
    }

    private static String directChildText(Element parent, String tagName) {
        Element child = directChild(parent, tagName);
        return child == null ? null : child.getTextContent().trim();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String readQuietly(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            return "";
        }
    }
}
