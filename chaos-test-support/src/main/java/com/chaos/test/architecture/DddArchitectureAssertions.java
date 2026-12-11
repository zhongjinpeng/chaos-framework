package com.chaos.test.architecture;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * DDD 分层与对象命名的轻量源码约束。
 *
 * <p>该断言不要求业务项目引入字节码扫描框架，适用于模块化单体和普通 Maven 服务。
 * 业务项目在测试中传入 {@code src/main/java} 与业务根包即可。规则与理由见
 * {@code docs/standards/service-architecture-standards.md}。</p>
 *
 * <p>{@link #assertLayeredArchitecture(Path, String)} 与 {@link #assertModularBoundaries(Path, String, List)}
 * 为默认门禁；{@link #assertCrossModuleAccessOnlyViaFacade(Path, String, List)}、
 * {@link #assertExternalApiConfinedToAdapters(Path, String, List)} 与
 * {@link #assertRemoteAdaptersSelectedByProperty(Path, String)} 为更严格的按需（opt-in）规则。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class DddArchitectureAssertions {

    private static final List<String> DOMAIN_FORBIDDEN_IMPORTS = List.of(
            "org.springframework.",
            "jakarta.persistence.",
            "jakarta.servlet.",
            "com.baomidou.",
            "org.apache.ibatis.",
            ".infrastructure.",
            ".interfaces."
    );

    private static final Set<String> DOMAIN_FORBIDDEN_SUFFIXES = Set.of(
            "DO", "PO", "DTO", "Request", "Response", "Command", "Query", "Result", "Mapper", "Converter",
            "RepositoryImpl", "Controller"
    );

    private static final List<String> PORT_FORBIDDEN_SUFFIXES = List.of(
            "QueryRepository", "Repository", "Port", "Impl");

    private static final Pattern IMPORT_STATEMENT = Pattern.compile("\\bimport\\s+(?:static\\s+)?([A-Za-z0-9_.*]+)\\s*;");

    private static final Pattern CONFIGURATION_ANNOTATION = Pattern.compile(
            "@(?:org\\.springframework\\.context\\.annotation\\.)?Configuration(?![A-Za-z0-9_])");

    private static final Pattern PRIMARY_ANNOTATION = Pattern.compile(
            "@(?:org\\.springframework\\.context\\.annotation\\.)?Primary(?![A-Za-z0-9_])");

    private static final Pattern READ_MODEL_TYPE = Pattern.compile(
            "\\b(?:PageResult|PageQuery|[A-Z][A-Za-z0-9_]*(?:Result|DTO|Dto|Response|VO|Vo))\\b");

    private static final Pattern AGGREGATE_REPOSITORY_EXTENDS = Pattern.compile(
            "\\binterface\\s+\\w+(?:\\s*<[^>{]*>)?\\s+extends\\s+[^{]*\\bRepository\\s*<");

    private static final Pattern ENUM_DECLARATION = Pattern.compile("\\benum\\s+([A-Z][A-Za-z0-9_]*)");

    private static final Pattern RECORD_HEADER = Pattern.compile("\\brecord\\s+\\w+\\s*(?:<[^>]*>)?\\s*\\(([^)]*)\\)");

    private static final Pattern FIELD_DECLARATION = Pattern.compile(
            "(?m)^\\s*(?:(?:private|protected|public|final|static|transient|volatile)\\s+)+"
                    + "([A-Za-z0-9_.<>,\\s?\\[\\]]+?)\\s+\\w+\\s*(?:=[^;]*)?;");

    private DddArchitectureAssertions() {
    }

    /**
     * 校验约定式 DDD 目录、依赖方向和边界对象位置。
     *
     * @param javaSourceRoot Maven 主源码目录
     * @param basePackage 业务根包，例如 {@code com.example.order}
     */
    public static void assertLayeredArchitecture(Path javaSourceRoot, String basePackage) {
        Path boundedContext = javaSourceRoot.resolve(basePackage.replace('.', '/'));
        List<String> violations = new ArrayList<>();
        if (!Files.isDirectory(boundedContext)) {
            violations.add("业务根包不存在: " + boundedContext);
        } else {
            inspectDomain(boundedContext.resolve("domain"), basePackage, violations);
            inspectDomainLayout(boundedContext.resolve("domain"), violations);
            inspectBoundaryPackage(boundedContext.resolve("application/command"), "Command", violations);
            inspectBoundaryPackage(boundedContext.resolve("application/query"), "Query", violations);
            inspectBoundaryPackage(boundedContext.resolve("application/result"), "Result", violations);
            inspectApplicationServices(boundedContext.resolve("application"), violations);
            inspectApplicationDependencies(boundedContext.resolve("application"), basePackage, violations);
            inspectApplicationPorts(boundedContext.resolve("application/port"), violations);
            inspectResultsDoNotExposeDomainEnums(boundedContext, violations);
            inspectBoundaryPackage(boundedContext.resolve("interfaces"), violations);
            forbidImports(boundedContext.resolve("interfaces"), List.of(basePackage + ".domain."),
                    "接口层禁止依赖领域层（领域枚举、聚合不得出现在 Request/Response，经 application.result 的编码字段输出）",
                    violations);
            inspectPersistencePackage(boundedContext.resolve("infrastructure/persistence"), violations);
            forbidImports(boundedContext.resolve("infrastructure/persistence/po"), List.of(basePackage + ".domain."),
                    "PO 禁止依赖领域层（只保存稳定编码，枚举映射放在 persistence.converter）", violations);
            inspectRepositoryImplementations(
                    boundedContext.resolve("infrastructure/persistence/repository"), basePackage, violations);
            inspectQueryImplementations(
                    boundedContext.resolve("infrastructure/persistence/query"), basePackage, violations);
            inspectConfigurationPlacement(boundedContext, violations);
        }
        assertTrue(violations.isEmpty(), () -> "DDD 架构约束不满足:\n" + String.join("\n", violations));
    }

    /**
     * 校验模块化单体内部各业务模块间的调用边界。
     *
     * <p>业务模块之间不得直接 import 对方的 {@code application}、{@code domain} 或 {@code infrastructure} 包，
     * 必须通过 {@code facade}、{@code interfaces} 或领域事件协作。</p>
     *
     * @param javaSourceRoot Maven 主源码目录
     * @param basePackage 工程根包，例如 {@code com.example.app}
     * @param moduleNames 业务模块子包名列表，例如 {@code List.of("order", "inventory")}
     */
    public static void assertModularBoundaries(Path javaSourceRoot, String basePackage, List<String> moduleNames) {
        Path root = javaSourceRoot.resolve(basePackage.replace('.', '/'));
        List<String> violations = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            violations.add("工程根包不存在: " + root);
        } else {
            List<String> internalSubPackages = List.of(
                    ".application.", ".application;",
                    ".domain.", ".domain;",
                    ".infrastructure.", ".infrastructure;",
                    ".infra.", ".infra;");
            for (String caller : moduleNames) {
                Path callerDir = root.resolve(caller);
                for (Path file : javaFiles(callerDir, violations)) {
                    String source = read(file, violations);
                    Matcher matcher = IMPORT_STATEMENT.matcher(source);
                    while (matcher.find()) {
                        String imported = matcher.group(1);
                        for (String target : moduleNames) {
                            if (target.equals(caller)) {
                                continue;
                            }
                            String targetPrefix = basePackage + "." + target + ".";
                            if (imported.startsWith(targetPrefix)) {
                                String rest = "." + imported.substring(targetPrefix.length());
                                boolean forbidden = internalSubPackages.stream().anyMatch(rest::startsWith);
                                if (forbidden) {
                                    violations.add(file + " 跨模块非法依赖 " + target + " 内部实现: " + imported);
                                }
                            }
                        }
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(), () -> "模块化边界约束不满足:\n" + String.join("\n", violations));
    }

    /**
     * 按需规则：模块化单体内业务包之间只允许经对方的 {@code facade} 包协作（比 {@link #assertModularBoundaries} 更严格）。
     *
     * <ul>
     *     <li>调用方只能 import 兄弟业务包 {@code <module>.facade..} 下的类型（门面接口、{@code facade.command}、
     *     {@code facade.dto}、{@code facade.event}），不得引用其 {@code interfaces} 或任何其他包；</li>
     *     <li>{@code facade} 包自身不得 import 本业务包的 {@code domain}、{@code application}、{@code infrastructure}、
     *     {@code interfaces}，避免内部类型经门面签名泄漏；</li>
     *     <li>{@code facade} 根包下的类型以 {@code Facade} 结尾，{@code facade/command}、{@code facade/dto}、
     *     {@code facade/event} 分别以 {@code Command}、{@code DTO}、{@code Event} 结尾；</li>
     *     <li>门面实现 {@code *FacadeImpl} 是进程内调用的入站适配器，与 Controller 同属接口层，放在本业务包的
     *     {@code interfaces/facade}：只做门面类型与应用层命令、结果之间的转换，业务和事务由应用服务负责。</li>
     * </ul>
     *
     * @param javaSourceRoot Maven 主源码目录
     * @param basePackage 工程根包，例如 {@code com.example.mall}
     * @param moduleNames 业务包名列表，例如 {@code List.of("inventory", "checkout")}
     * @since 1.0.1
     */
    public static void assertCrossModuleAccessOnlyViaFacade(
            Path javaSourceRoot, String basePackage, List<String> moduleNames) {
        Path root = javaSourceRoot.resolve(basePackage.replace('.', '/'));
        List<String> violations = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            violations.add("工程根包不存在: " + root);
        } else {
            for (String module : moduleNames) {
                Path moduleDir = root.resolve(module);
                String modulePackage = basePackage + "." + module;
                for (Path file : javaFiles(moduleDir, violations)) {
                    for (String imported : imports(read(file, violations))) {
                        for (String target : moduleNames) {
                            String targetPrefix = basePackage + "." + target + ".";
                            if (!target.equals(module) && imported.startsWith(targetPrefix)
                                    && !imported.startsWith(targetPrefix + "facade.")) {
                                violations.add(file + " 跨业务包只允许依赖 " + target + ".facade: " + imported);
                            }
                        }
                    }
                    String normalized = file.toString().replace('\\', '/');
                    if (typeName(file).endsWith("FacadeImpl") && !normalized.contains("/interfaces/facade/")) {
                        violations.add(file + " 门面实现 *FacadeImpl 应放在 interfaces/facade");
                    }
                }
                Path facade = moduleDir.resolve("facade");
                forbidImports(facade, List.of(
                                modulePackage + ".domain.", modulePackage + ".application.",
                                modulePackage + ".infrastructure.", modulePackage + ".interfaces."),
                        "facade 只能暴露 facade.command/dto/event 自有类型，禁止引用本业务包内部实现", violations);
                for (Path file : directJavaFiles(facade, violations)) {
                    if (!typeName(file).endsWith("Facade")) {
                        violations.add(file + " facade 根包类型应以 Facade 结尾");
                    }
                }
                inspectPathSuffix(facade.resolve("command"), "Command", violations);
                inspectPathSuffix(facade.resolve("dto"), "DTO", violations);
                inspectPathSuffix(facade.resolve("event"), "Event", violations);
            }
        }
        assertTrue(violations.isEmpty(), () -> "门面协作约束不满足:\n" + String.join("\n", violations));
    }

    /**
     * 按需规则：外部服务 {@code *-api} 契约类型（DTO、Request、客户端接口、集成事件）只允许出现在适配器中（防腐层）。
     *
     * <p>允许位置：{@code infrastructure/client/**}（远程调用适配器与 HTTP 接口）、{@code infrastructure/config/**}
     * （装配客户端）、{@code interfaces/messaging/**}（集成事件监听器，收到后先转换为本地命令）。
     * {@code application}、{@code domain}、{@code interfaces/rest} 等其他位置使用本服务自己的端口 DTO。</p>
     *
     * @param javaSourceRoot Maven 主源码目录
     * @param basePackage 业务包根包，例如 {@code com.example.mall.checkout}
     * @param externalApiPackages 外部契约包前缀，例如 {@code List.of("com.example.order.api")}
     * @since 1.0.1
     */
    public static void assertExternalApiConfinedToAdapters(
            Path javaSourceRoot, String basePackage, List<String> externalApiPackages) {
        Path boundedContext = javaSourceRoot.resolve(basePackage.replace('.', '/'));
        List<String> violations = new ArrayList<>();
        if (!Files.isDirectory(boundedContext)) {
            violations.add("业务根包不存在: " + boundedContext);
        } else {
            List<Path> allowed = List.of(
                    boundedContext.resolve("infrastructure/client"),
                    boundedContext.resolve("infrastructure/config"),
                    boundedContext.resolve("interfaces/messaging"));
            inspectExternalApiImports(boundedContext, allowed, externalApiPackages, violations);
        }
        assertTrue(violations.isEmpty(), () -> "外部契约防腐约束不满足:\n" + String.join("\n", violations));
    }

    /**
     * 按需规则：同一端口的多个远程适配器按配置属性（{@code @ConditionalOnProperty}）选择，
     * {@code infrastructure/client/**} 下禁止使用 {@code @Primary}。
     *
     * @param javaSourceRoot Maven 主源码目录
     * @param basePackage 业务包根包
     * @since 1.0.1
     */
    public static void assertRemoteAdaptersSelectedByProperty(Path javaSourceRoot, String basePackage) {
        Path client = javaSourceRoot.resolve(basePackage.replace('.', '/')).resolve("infrastructure/client");
        List<String> violations = new ArrayList<>();
        forbidAnnotation(client, PRIMARY_ANNOTATION,
                "远程适配器禁止 @Primary，按配置属性 + @ConditionalOnProperty 选择实现", violations);
        assertTrue(violations.isEmpty(), () -> "远程适配器选择约束不满足:\n" + String.join("\n", violations));
    }

    static void inspectExternalApiImports(
            Path scanRoot, List<Path> allowedDirs, List<String> externalApiPackages, List<String> violations) {
        for (Path file : javaFiles(scanRoot, violations)) {
            if (allowedDirs.stream().anyMatch(file::startsWith)) {
                continue;
            }
            for (String imported : imports(read(file, violations))) {
                for (String apiPackage : externalApiPackages) {
                    if (imported.equals(apiPackage) || imported.startsWith(apiPackage + ".")) {
                        violations.add(file + " 外部契约类型只允许出现在适配器中: " + imported);
                    }
                }
            }
        }
    }

    static void forbidAnnotation(Path directory, Pattern annotation, String message, List<String> violations) {
        for (Path file : javaFiles(directory, violations)) {
            if (annotation.matcher(stripCommentsAndStrings(read(file, violations))).find()) {
                violations.add(file + " " + message);
            }
        }
    }

    private static void inspectDomainLayout(Path domain, List<String> violations) {
        for (Path file : directJavaFiles(domain.resolve("model"), violations)) {
            violations.add(file + " 领域模型应放在 domain/model/<聚合名小写>/ 子包（共用值对象放 domain/model/shared）");
        }
        for (Path file : javaFiles(domain.resolve("repository"), violations)) {
            String name = typeName(file);
            String codeOnly = stripCommentsAndStrings(read(file, violations));
            if (!name.endsWith("Repository")) {
                violations.add(file + " domain/repository 类型应以 Repository 结尾");
            }
            if (name.endsWith("QueryRepository")) {
                violations.add(file + " 读侧查询应放在 application/port/*Queries，领域仓储只负责聚合写入");
            }
            if (codeOnly.contains(" interface ") || codeOnly.startsWith("interface ")) {
                if (!AGGREGATE_REPOSITORY_EXTENDS.matcher(codeOnly).find()) {
                    violations.add(file + " 聚合仓储应继承 com.chaos.domain.repository.Repository<A, ID>");
                }
            }
            Matcher readModel = READ_MODEL_TYPE.matcher(codeOnly);
            if (readModel.find()) {
                violations.add(file + " 聚合仓储不得引用分页或读模型类型: " + readModel.group());
            }
        }
        inspectPathSuffix(domain.resolve("event"), "Event", violations);
    }

    private static void inspectApplicationDependencies(Path application, String basePackage, List<String> violations) {
        forbidImports(application, List.of(basePackage + ".infrastructure.", basePackage + ".interfaces."),
                "应用层禁止依赖基础设施层或接口层，经 application.port 端口反转依赖", violations);
    }

    private static void inspectApplicationPorts(Path port, List<String> violations) {
        for (Path file : directJavaFiles(port, violations)) {
            String name = typeName(file);
            for (String suffix : PORT_FORBIDDEN_SUFFIXES) {
                if (name.endsWith(suffix)) {
                    violations.add(file + " application/port 端口按职责命名（读端口 *Queries，外部能力如 OrderPlacement、"
                            + "SessionRevoker），不使用 " + suffix + " 后缀");
                    break;
                }
            }
        }
        inspectPathSuffix(port.resolve("dto"), "DTO", violations);
    }

    private static void inspectResultsDoNotExposeDomainEnums(Path boundedContext, List<String> violations) {
        Set<String> domainEnums = new java.util.HashSet<>();
        for (Path file : javaFiles(boundedContext.resolve("domain"), violations)) {
            Matcher matcher = ENUM_DECLARATION.matcher(stripCommentsAndStrings(read(file, violations)));
            while (matcher.find()) {
                domainEnums.add(matcher.group(1));
            }
        }
        if (domainEnums.isEmpty()) {
            return;
        }
        for (Path file : javaFiles(boundedContext.resolve("application/result"), violations)) {
            String codeOnly = stripCommentsAndStrings(read(file, violations));
            List<String> declaredTypes = new ArrayList<>();
            Matcher header = RECORD_HEADER.matcher(codeOnly);
            while (header.find()) {
                declaredTypes.add(header.group(1));
            }
            Matcher field = FIELD_DECLARATION.matcher(codeOnly);
            while (field.find()) {
                declaredTypes.add(field.group(1));
            }
            for (String declared : declaredTypes) {
                for (String enumName : domainEnums) {
                    if (Pattern.compile("\\b" + enumName + "\\b").matcher(declared).find()) {
                        violations.add(file + " Result 字段不得使用领域枚举 " + enumName + "，改用稳定编码 String");
                    }
                }
            }
        }
    }

    private static void inspectRepositoryImplementations(Path repository, String basePackage, List<String> violations) {
        for (Path file : javaFiles(repository, violations)) {
            String name = typeName(file);
            List<String> imported = imports(read(file, violations));
            if (name.endsWith("RepositoryImpl")) {
                imported.stream().filter(type -> type.startsWith(basePackage + ".application.port."))
                        .forEach(type -> violations.add(file
                                + " 聚合写仓储实现不得同时实现读端口，读端口实现放 persistence/query/*QueriesImpl: " + type));
            }
        }
    }

    private static void inspectQueryImplementations(Path query, String basePackage, List<String> violations) {
        for (Path file : javaFiles(query, violations)) {
            imports(read(file, violations)).stream()
                    .filter(type -> type.startsWith(basePackage + ".domain.repository."))
                    .forEach(type -> violations.add(file + " 读端口实现不得同时实现聚合写仓储: " + type));
        }
    }

    private static void inspectConfigurationPlacement(Path boundedContext, List<String> violations) {
        Path config = boundedContext.resolve("infrastructure/config");
        for (Path file : javaFiles(boundedContext, violations)) {
            if (file.startsWith(config)) {
                continue;
            }
            if (CONFIGURATION_ANNOTATION.matcher(stripCommentsAndStrings(read(file, violations))).find()) {
                violations.add(file + " Spring @Configuration 应放在 infrastructure/config"
                        + "（服务级装配放在多业务包服务的根 config 包）");
            }
        }
    }

    static void forbidImports(Path directory, List<String> forbiddenPrefixes, String message, List<String> violations) {
        for (Path file : javaFiles(directory, violations)) {
            for (String imported : imports(read(file, violations))) {
                forbiddenPrefixes.stream().filter(imported::startsWith).findFirst()
                        .ifPresent(prefix -> violations.add(file + " " + message + ": " + imported));
            }
        }
    }

    static List<String> imports(String source) {
        List<String> imported = new ArrayList<>();
        Matcher matcher = IMPORT_STATEMENT.matcher(stripCommentsAndStrings(source));
        while (matcher.find()) {
            imported.add(matcher.group(1));
        }
        return imported;
    }

    static List<Path> directJavaFiles(Path directory, List<String> violations) {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> paths = Files.list(directory)) {
            return paths.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".java"))
                    .sorted()
                    .toList();
        } catch (IOException ex) {
            violations.add("无法扫描源码目录 " + directory + ": " + ex.getMessage());
            return List.of();
        }
    }

    private static void inspectDomain(Path domain, String basePackage, List<String> violations) {
        forbidImports(domain, List.of(basePackage + ".application."), "领域层禁止依赖应用层", violations);
        for (Path file : javaFiles(domain, violations)) {
            String source = read(file, violations);
            String name = typeName(file);
            DOMAIN_FORBIDDEN_SUFFIXES.stream()
                    .filter(name::endsWith)
                    .findFirst()
                    .ifPresent(suffix -> violations.add(file + " 领域类型不应使用技术后缀 " + suffix));
            source.lines().map(String::trim).filter(line -> line.startsWith("import ")).forEach(line ->
                    DOMAIN_FORBIDDEN_IMPORTS.stream()
                            .filter(line::contains)
                            .forEach(prefix -> violations.add(file + " 领域层禁止依赖 " + prefix)));
        }
    }

    private static void inspectBoundaryPackage(Path directory, String suffix, List<String> violations) {
        for (Path file : javaFiles(directory, violations)) {
            if (!typeName(file).endsWith(suffix)) {
                violations.add(file + " 应以 " + suffix + " 结尾");
            }
        }
    }

    private static void inspectBoundaryPackage(Path interfaces, List<String> violations) {
        for (Path file : javaFiles(interfaces, violations)) {
            String normalized = file.toString().replace('\\', '/');
            String name = typeName(file);
            String source = read(file, violations);
            String codeOnly = stripCommentsAndStrings(source);
            if (normalized.contains("/request/") && !name.endsWith("Request")) {
                violations.add(file + " request 包类型应以 Request 结尾");
            }
            if (normalized.contains("/response/") && !name.endsWith("Response")) {
                violations.add(file + " response 包类型应以 Response 结尾");
            }
            if (normalized.contains("/interfaces/facade/") && !name.endsWith("FacadeImpl")) {
                violations.add(file + " interfaces/facade 包类型应以 FacadeImpl 结尾");
            }
            if (name.endsWith("Controller") && codeOnly.contains(" record ")) {
                violations.add(file + " Controller 不应内嵌声明 Request/Response");
            }
            source.lines().map(String::trim).filter(line -> line.startsWith("import ")).forEach(line -> {
                if (line.contains(".infrastructure.")) {
                    violations.add(file + " 接口层禁止直接依赖基础设施层实现: " + line);
                }
            });
        }
    }

    private static void inspectApplicationServices(Path application, List<String> violations) {
        for (Path file : javaFiles(application, violations)) {
            String codeOnly = stripCommentsAndStrings(read(file, violations));
            if (typeName(file).endsWith("ApplicationService") && codeOnly.contains(" record ")) {
                violations.add(file + " ApplicationService 不应内嵌声明 Command/Query/Result 或辅助记录");
            }
        }
    }

    static String stripCommentsAndStrings(String source) {
        StringBuilder out = new StringBuilder(source.length());
        int i = 0;
        int len = source.length();
        while (i < len) {
            char c = source.charAt(i);
            if (c == '/' && i + 1 < len && source.charAt(i + 1) == '/') {
                while (i < len && source.charAt(i) != '\n') {
                    i++;
                }
            } else if (c == '/' && i + 1 < len && source.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < len && !(source.charAt(i) == '*' && source.charAt(i + 1) == '/')) {
                    if (source.charAt(i) == '\n') {
                        out.append('\n');
                    }
                    i++;
                }
                i += 2;
            } else if (c == '"') {
                out.append('"');
                i++;
                while (i < len && source.charAt(i) != '"') {
                    if (source.charAt(i) == '\\' && i + 1 < len) {
                        i += 2;
                    } else {
                        i++;
                    }
                }
                if (i < len) {
                    out.append('"');
                    i++;
                }
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static void inspectPersistencePackage(Path persistence, List<String> violations) {
        inspectPathSuffix(persistence.resolve("po"), "PO", violations);
        inspectPathSuffix(persistence.resolve("mapper"), "Mapper", violations);
        inspectPathSuffix(persistence.resolve("converter"), "Converter", violations);
        inspectPathSuffix(persistence.resolve("repository"), "RepositoryImpl", violations);
        inspectPathSuffix(persistence.resolve("query"), "QueriesImpl", violations);
    }

    static void inspectPathSuffix(Path directory, String suffix, List<String> violations) {
        for (Path file : javaFiles(directory, violations)) {
            if (!typeName(file).endsWith(suffix)) {
                violations.add(file + " 应以 " + suffix + " 结尾");
            }
        }
    }

    static List<Path> javaFiles(Path directory, List<String> violations) {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> paths = Files.walk(directory)) {
            return paths.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".java"))
                    .sorted()
                    .toList();
        } catch (IOException ex) {
            violations.add("无法扫描源码目录 " + directory + ": " + ex.getMessage());
            return List.of();
        }
    }

    static String read(Path file, List<String> violations) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            violations.add("无法读取源码 " + file + ": " + ex.getMessage());
            return "";
        }
    }

    static String typeName(Path file) {
        String name = file.getFileName().toString();
        return name.substring(0, name.length() - ".java".length());
    }
}
