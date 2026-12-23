package com.chaos.test.architecture;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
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
 * {@link #assertRootPackagesDoNotCoupleModules(Path, String, List)}、
 * {@link #assertModulesHaveFourLayers(Path, String, List)}、
 * {@link #assertExternalApiConfinedToAdapters(Path, String, List)}、
 * {@link #assertRemoteAdaptersSelectedByProperty(Path, String)}、
 * {@link #assertStrictPackageConventions(Path, String)}、
 * {@link #assertApplicationServicesDoNotReturnDomainModels(Path, String)}、
 * {@link #assertApplicationServicesHaveSingleConstructor(Path, String)}、
 * {@link #assertCollaboratorFieldsMatchTypeName(Path, String)}、
 * {@link #assertApplicationPortsImplementedOnlyInInfrastructure(Path, String)}、
 * {@link #assertWritePortsDoNotAcceptApplicationResults(Path, String)}、
 * {@link #assertApplicationContractsDoNotDependOnServices(Path, String)} 与
 * {@link #assertApplicationServiceHelpersArePackagePrivate(Path, String)} 为更严格的按需（opt-in）规则。</p>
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

    /**
     * 协作者字段命名对齐校验的默认类型后缀集合。
     *
     * @since 4.3.0
     */
    public static final Set<String> DEFAULT_COLLABORATOR_SUFFIXES = Set.of(
            "Queries",
            "Repository",
            "Facade",
            "Store",
            "Catalog",
            "Lookup",
            "Allocator",
            "Log",
            "Ledger",
            "Counter",
            "Refresher",
            "Engine",
            "Renderer",
            "Evaluator",
            "Inspector",
            "Storage",
            "Validator",
            "Fetcher",
            "Converter",
            "Copier",
            "Deleter",
            "Importer",
            "Provisioning",
            "Guard",
            "Occupation",
            "Rows",
            "Client",
            "Gateway",
            "Service",
            "Assembler",
            "Mapper",
            "Port",
            "Adapter",
            "HttpApi",
            "Context",
            "Interceptor",
            "SideEffects",
            "Utils",
            "ProxyFactory",
            "Clients",
            "Discoverer",
            "Exchange");

    private static final List<String> DATA_PACKAGE_SEGMENTS = List.of(
            "/domain/model/",
            "/domain/event/",
            "/domain/exception/",
            "/application/command/",
            "/application/query/",
            "/application/result/",
            "/interfaces/request/",
            "/interfaces/response/",
            "/infrastructure/persistence/po/",
            "/facade/dto/",
            "/port/dto/");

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

    private static final Pattern RECORD_DECLARATION = Pattern.compile(
            "((?:\\b(?:public|protected|private|static|final|strictfp)\\b\\s+)*)"
                    + "\\brecord\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*(?:<[^(){};]*>)?\\s*\\(");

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
     *     {@code interfaces/facade}：只做门面类型与应用层命令、结果之间的转换，业务和事务由应用服务负责；</li>
     *     <li>本业务包的 {@code domain} 与 {@code infrastructure} 不得依赖自身 {@code facade}；
     *     {@code application} 不得依赖自身 {@code facade} 接口、命令或 DTO（仅允许发布自身 {@code facade.event} 事件）。</li>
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
                    String ownFacadePrefix = modulePackage + ".facade.";
                    boolean inDomainOrInfra = normalized.contains("/" + module + "/domain/")
                            || normalized.contains("/" + module + "/infrastructure/");
                    boolean inApplication = normalized.contains("/" + module + "/application/");
                    if (inDomainOrInfra || inApplication) {
                        for (String imported : imports(read(file, violations))) {
                            if (!imported.startsWith(ownFacadePrefix)) {
                                continue;
                            }
                            if (inApplication && imported.startsWith(ownFacadePrefix + "event.")) {
                                continue;
                            }
                            violations.add(file
                                    + " 内部层不得反向依赖本模块 facade（application 仅允许发布自身 facade.event）: "
                                    + imported);
                        }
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
     * 按需规则：多业务包服务的根包 {@code shared} 与 {@code config} 不得成为业务包之间的隐性耦合点。
     *
     * <ul>
     *     <li>{@code shared} 放各业务包共用的代码，不得依赖任何业务包，也不得依赖根 {@code config}；</li>
     *     <li>根 {@code config} 只做服务级装配与跨业务包桥接，业务包不得依赖它。</li>
     * </ul>
     *
     * <p>服务没有 {@code shared} 或根 {@code config} 时，对应规则不产生违规。</p>
     *
     * @param javaSourceRoot Maven 主源码目录
     * @param basePackage 工程根包，例如 {@code com.example.mall}
     * @param moduleNames 业务包名列表，例如 {@code List.of("inventory", "checkout")}
     * @since 4.4.0
     */
    public static void assertRootPackagesDoNotCoupleModules(
            Path javaSourceRoot, String basePackage, List<String> moduleNames) {
        Path root = javaSourceRoot.resolve(basePackage.replace('.', '/'));
        List<String> violations = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            violations.add("工程根包不存在: " + root);
        } else {
            String configPrefix = basePackage + ".config.";
            List<String> forbiddenInShared = new ArrayList<>(moduleNames.stream()
                    .map(module -> basePackage + "." + module + ".").toList());
            forbiddenInShared.add(configPrefix);
            forbidImports(root.resolve("shared"), forbiddenInShared, "shared 不得依赖业务包或根 config", violations);
            for (String module : moduleNames) {
                forbidImports(requireModule(root, module, violations), List.of(configPrefix),
                        "业务包不得依赖根 config（公共代码放 shared）", violations);
            }
        }
        assertTrue(violations.isEmpty(), () -> "根包 shared / config 边界约束不满足:\n" + String.join("\n", violations));
    }

    /**
     * 按需规则：每个业务包都具备 {@code interfaces}、{@code application}、{@code domain}、{@code infrastructure} 四层，
     * 且每层至少有一个源码文件。
     *
     * @param javaSourceRoot Maven 主源码目录
     * @param basePackage 工程根包，例如 {@code com.example.mall}
     * @param moduleNames 业务包名列表，例如 {@code List.of("inventory", "checkout")}
     * @since 4.4.0
     */
    public static void assertModulesHaveFourLayers(Path javaSourceRoot, String basePackage, List<String> moduleNames) {
        Path root = javaSourceRoot.resolve(basePackage.replace('.', '/'));
        List<String> violations = new ArrayList<>();
        for (String module : moduleNames) {
            Path moduleDir = requireModule(root, module, violations);
            for (String layer : List.of("interfaces", "application", "domain", "infrastructure")) {
                if (Files.isDirectory(moduleDir) && javaFiles(moduleDir.resolve(layer), violations).isEmpty()) {
                    violations.add(moduleDir + " 缺少 " + layer + " 层");
                }
            }
        }
        assertTrue(violations.isEmpty(), () -> "业务包四层结构不完整:\n" + String.join("\n", violations));
    }

    /** 业务包名写错时必须报错，否则规则会因为扫不到文件而静默通过。 */
    private static Path requireModule(Path root, String module, List<String> violations) {
        Path moduleDir = root.resolve(module);
        if (!Files.isDirectory(moduleDir)) {
            violations.add("业务包不存在: " + moduleDir);
        }
        return moduleDir;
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

    /**
     * 按需规则：{@code *ApplicationService} 的所有 {@code public} 方法不得直接返回 {@code domain.model.*}
     * 领域聚合、实体或值对象（包含泛型参数、数组与通配符边界），统一返回 {@code *Result}、基本类型或 {@code void}。
     *
     * @param javaSourceRoot Maven 主源码目录
     * @param basePackage 工程或限界上下文根包
     * @since 4.3.0
     */
    public static void assertApplicationServicesDoNotReturnDomainModels(Path javaSourceRoot, String basePackage) {
        Path root = javaSourceRoot.resolve(basePackage.replace('.', '/'));
        List<String> violations = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            violations.add("源码根目录不存在: " + root);
        } else {
            ClassLoader loader = resolveClassLoader();
            for (Path file : javaFiles(root, violations)) {
                if (!file.getFileName().toString().endsWith("ApplicationService.java")) {
                    continue;
                }
                Class<?> serviceClass = loadClass(javaSourceRoot, file, loader, violations);
                if (serviceClass == null) {
                    continue;
                }
                for (Method method : serviceClass.getDeclaredMethods()) {
                    if (!Modifier.isPublic(method.getModifiers()) || method.isSynthetic() || method.isBridge()) {
                        continue;
                    }
                    if (containsDomainModelType(method.getGenericReturnType())) {
                        violations.add(serviceClass.getSimpleName()
                                + "#" + method.getName()
                                + " -> " + method.getGenericReturnType().getTypeName());
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(),
                () -> "*ApplicationService 的 public 方法不得直接返回 domain.model.* 领域模型:\n"
                        + String.join("\n", violations));
    }

    /**
     * 按需规则：{@code *ApplicationService} 必须保持唯一主构造器，禁止堆叠仅用于测试的兼容重载构造器。
     *
     * @param javaSourceRoot Maven 主源码目录
     * @param basePackage 工程或限界上下文根包
     * @since 4.3.0
     */
    public static void assertApplicationServicesHaveSingleConstructor(Path javaSourceRoot, String basePackage) {
        Path root = javaSourceRoot.resolve(basePackage.replace('.', '/'));
        List<String> violations = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            violations.add("源码根目录不存在: " + root);
        } else {
            ClassLoader loader = resolveClassLoader();
            for (Path file : javaFiles(root, violations)) {
                if (!file.getFileName().toString().endsWith("ApplicationService.java")) {
                    continue;
                }
                Class<?> serviceClass = loadClass(javaSourceRoot, file, loader, violations);
                if (serviceClass == null) {
                    continue;
                }
                long constructors = Arrays.stream(serviceClass.getDeclaredConstructors())
                        .filter(constructor -> !constructor.isSynthetic())
                        .count();
                if (constructors != 1) {
                    violations.add(serviceClass.getSimpleName() + " constructors=" + constructors);
                }
            }
        }
        assertTrue(violations.isEmpty(),
                () -> "*ApplicationService 须保持唯一主构造器:\n" + String.join("\n", violations));
    }

    /**
     * 按需规则：非数据承载类中的协作者实例字段命名须与字段类型的小驼峰全称保持一致（同类型存在多个字段时豁免），
     * 使用 {@link #DEFAULT_COLLABORATOR_SUFFIXES} 识别协作者类型。
     *
     * @param javaSourceRoot Maven 主源码目录
     * @param basePackage 工程或限界上下文根包
     * @since 4.3.0
     */
    public static void assertCollaboratorFieldsMatchTypeName(Path javaSourceRoot, String basePackage) {
        assertCollaboratorFieldsMatchTypeName(javaSourceRoot, basePackage, DEFAULT_COLLABORATOR_SUFFIXES);
    }

    /**
     * 按需规则：非数据承载类中的协作者实例字段命名须与字段类型的小驼峰全称保持一致（同类型存在多个字段时豁免）。
     *
     * @param javaSourceRoot Maven 主源码目录
     * @param basePackage 工程或限界上下文根包
     * @param collaboratorSuffixes 识别协作者类型的简单类名后缀集合
     * @since 4.3.0
     */
    public static void assertCollaboratorFieldsMatchTypeName(
            Path javaSourceRoot, String basePackage, Set<String> collaboratorSuffixes) {
        Path root = javaSourceRoot.resolve(basePackage.replace('.', '/'));
        List<String> violations = new ArrayList<>();
        Set<String> suffixes = collaboratorSuffixes == null ? Set.of() : Set.copyOf(collaboratorSuffixes);
        if (!Files.isDirectory(root)) {
            violations.add("源码根目录不存在: " + root);
        } else {
            ClassLoader loader = resolveClassLoader();
            for (Path file : javaFiles(root, violations)) {
                String normalized = file.toString().replace('\\', '/');
                if (isDataPackage(normalized)) {
                    continue;
                }
                Class<?> clazz = loadClass(javaSourceRoot, file, loader, violations);
                if (clazz == null || clazz.isInterface() || clazz.isEnum()
                        || clazz.isRecord() || clazz.isAnnotation()) {
                    continue;
                }
                Map<Class<?>, Integer> typeCounts = new HashMap<>();
                for (Field field : clazz.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers()) || field.isSynthetic()) {
                        continue;
                    }
                    typeCounts.merge(field.getType(), 1, Integer::sum);
                }
                for (Field field : clazz.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers()) || field.isSynthetic()) {
                        continue;
                    }
                    Class<?> fieldType = field.getType();
                    if (typeCounts.getOrDefault(fieldType, 0) > 1
                            || !isCollaboratorType(fieldType, suffixes)) {
                        continue;
                    }
                    String simple = fieldType.getSimpleName();
                    String expected = Character.toLowerCase(simple.charAt(0)) + simple.substring(1);
                    if (!field.getName().equals(expected)) {
                        violations.add(clazz.getSimpleName()
                                + "#" + field.getName()
                                + " (" + simple + ") -> " + expected);
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(),
                () -> "协作者字段命名须与类型小驼峰全称保持一致（同类型多字段除外）:\n"
                        + String.join("\n", violations));
    }

    /**
     * 按需规则：严格包结构与命名收口检查。
     *
     * <ul>
     *     <li>禁止残留 {@code *Port.java}、{@code *QueryAdapter.java}、{@code *Criteria.java}；</li>
     *     <li>禁止残留 {@code /application/query/port/}、{@code /application/support/}、
     *     {@code /application/document/}、{@code /application/criteria/}、
     *     {@code /infrastructure/persistence/adapter/} 等历史杂物包；</li>
     *     <li>{@code /infrastructure/persistence/store/*.java} 须以 {@code Impl.java} 结尾、
     *     标注 {@code @Repository} 并实现对应端口接口。</li>
     * </ul>
     *
     * @param javaSourceRoot Maven 主源码目录
     * @param basePackage 工程或限界上下文根包
     * @since 4.3.0
     */
    public static void assertStrictPackageConventions(Path javaSourceRoot, String basePackage) {
        Path root = javaSourceRoot.resolve(basePackage.replace('.', '/'));
        List<String> violations = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            violations.add("源码根目录不存在: " + root);
        } else {
            for (Path file : javaFiles(root, violations)) {
                String name = file.getFileName().toString();
                String normalized = file.toString().replace('\\', '/');
                if (name.endsWith("Port.java") || name.endsWith("QueryAdapter.java")) {
                    violations.add(file + " 端口与查询适配器应按业务角色命名（读端口 *Queries/*QueriesImpl），不得残留 *Port / *QueryAdapter");
                }
                if (name.endsWith("Criteria.java") || normalized.contains("/application/criteria/")) {
                    violations.add(file + " 查询条件应统一收敛至 application/query/*Query，不得残留 *Criteria 或 application/criteria");
                }
                if (normalized.contains("/application/query/port/")) {
                    violations.add(file + " 读侧查询端口应统一位于 application/port，不得残留 application/query/port");
                }
                if (normalized.contains("/application/support/")) {
                    violations.add(file + " application 层应保持 command/query/result/port/service 清晰结构，不得残留 application/support");
                }
                if (normalized.contains("/application/document/")) {
                    violations.add(file + " 不得残留 application/document 历史目录，请按职责收敛至 application/port 或 domain");
                }
                if (normalized.contains("/infrastructure/persistence/adapter/")) {
                    violations.add(file + " persistence 层应按 repository/、query/、store/ 拆分，不得残留 infrastructure/persistence/adapter");
                }
                if (normalized.contains("/infrastructure/persistence/store/")) {
                    String codeOnly = stripCommentsAndStrings(read(file, violations));
                    if (!name.endsWith("Impl.java")
                            || !codeOnly.contains("@Repository")
                            || !codeOnly.contains("implements ")) {
                        violations.add(file + " infrastructure/persistence/store 下的非聚合持久化实现须以 Impl 结尾、标注 @Repository 并实现对应端口");
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(),
                () -> "严格包结构与命名收口约束不满足:\n" + String.join("\n", violations));
    }

    /**
     * 按需规则：{@code application/port}（含 {@code application/importexport/port}）下的出站端口
     * 仅允许由 {@code infrastructure} 层实现，且 {@code infrastructure/persistence/mapper} 下的
     * MyBatis Mapper 不得直接继承或实现应用层端口（须经 {@code persistence/store/*Impl} 或
     * {@code persistence/query/*QueriesImpl} 适配）。
     *
     * <p>服务级跨模块端口（例如 {@code common/port/*}）不在本断言拦截范围内。多业务包服务的根 {@code config}
     * 可以实现某个业务包的端口，用于桥接会造成反向依赖的跨包调用；单业务包服务没有这项例外。</p>
     *
     * @param javaSourceRoot Maven 主源码目录
     * @param basePackage 工程或限界上下文根包
     * @since 4.3.0
     */
    public static void assertApplicationPortsImplementedOnlyInInfrastructure(
            Path javaSourceRoot, String basePackage) {
        Path root = javaSourceRoot.resolve(basePackage.replace('.', '/'));
        List<String> violations = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            violations.add("源码根目录不存在: " + root);
        } else {
            ClassLoader loader = resolveClassLoader();
            List<Path> sources = javaFiles(root, violations);
            Map<Class<?>, String> ports = applicationPorts(javaSourceRoot, sources, loader, violations);
            for (Path file : sources) {
                String normalized = normalizePath(file);
                boolean allowedLocation = normalized.contains("/infrastructure/")
                        && !normalized.contains("/infrastructure/persistence/mapper/");
                if (allowedLocation) {
                    continue;
                }
                Class<?> candidate = loadClass(javaSourceRoot, file, loader, violations);
                if (candidate == null) {
                    continue;
                }
                for (Map.Entry<Class<?>, String> port : ports.entrySet()) {
                    boolean rootConfigBridge = relativePath(root, file).startsWith("config/")
                            && !port.getKey().getName().startsWith(basePackage + ".application.");
                    if (!rootConfigBridge && isPortImplementation(candidate, port.getKey())) {
                        violations.add(relativePath(root, file) + " -> " + port.getValue());
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(),
                () -> "application/port 仅允许由 infrastructure（且非 Mapper 直接继承）实现:\n"
                        + String.join("\n", violations));
    }

    /**
     * 按需规则：{@code application/port} 下非查询端口（文件名不以 {@code Queries.java} 结尾的接口）
     * 不得以 {@code application.result} 或 {@code application.importexport.result} 下的读模型作为方法入参
     * （递归检查泛型参数、数组与通配符边界）。
     *
     * <p>本规则仅约束方法入参，允许端口在读/返回路径返回 {@code *Result}；同时不约束
     * {@code application/importexport/port/*ExportWriter} 等导出写出端口。</p>
     *
     * @param javaSourceRoot Maven 主源码目录
     * @param basePackage 工程或限界上下文根包
     * @since 4.3.0
     */
    public static void assertWritePortsDoNotAcceptApplicationResults(
            Path javaSourceRoot, String basePackage) {
        Path root = javaSourceRoot.resolve(basePackage.replace('.', '/'));
        List<String> violations = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            violations.add("源码根目录不存在: " + root);
        } else {
            ClassLoader loader = resolveClassLoader();
            for (Path file : javaFiles(root, violations)) {
                String normalized = normalizePath(file);
                String fileName = file.getFileName().toString();
                if (!normalized.contains("/application/port/")
                        || normalized.contains("/application/port/dto/")
                        || fileName.endsWith("Queries.java")) {
                    continue;
                }
                Class<?> portType = loadClass(javaSourceRoot, file, loader, violations);
                if (portType == null || !portType.isInterface()) {
                    continue;
                }
                for (Method method : portType.getDeclaredMethods()) {
                    if (method.isSynthetic() || method.isBridge()) {
                        continue;
                    }
                    Set<String> resultTypes = new TreeSet<>();
                    for (Type paramType : method.getGenericParameterTypes()) {
                        collectApplicationResultTypes(paramType, resultTypes);
                    }
                    for (String resultType : resultTypes) {
                        violations.add(relativePath(root, file)
                                + "#" + method.getName()
                                + "(" + resultType + ")");
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(),
                () -> "application/port 下非查询端口不得以 application.result 读模型作为写入入参:\n"
                        + String.join("\n", violations));
    }

    /**
     * 按需规则：{@code application/{command,query,result}}（含 {@code application/importexport/{command,query,result}}）
     * 不得反向依赖 {@code application/service}（含 {@code import} 与全限定名引用）。
     *
     * @param javaSourceRoot Maven 主源码目录
     * @param basePackage 工程或限界上下文根包
     * @since 4.3.0
     */
    public static void assertApplicationContractsDoNotDependOnServices(
            Path javaSourceRoot, String basePackage) {
        Path root = javaSourceRoot.resolve(basePackage.replace('.', '/'));
        List<String> violations = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            violations.add("源码根目录不存在: " + root);
        } else {
            for (Path file : javaFiles(root, violations)) {
                if (!isApplicationContractPath(normalizePath(file))) {
                    continue;
                }
                String codeOnly = stripCommentsAndStrings(read(file, violations));
                if (codeOnly.contains(".application.service.")
                        || codeOnly.contains(".application.importexport.service.")) {
                    violations.add(relativePath(root, file) + " 不得反向依赖 application.service");
                }
            }
        }
        assertTrue(violations.isEmpty(),
                () -> "application/{command,query,result} 不得反向依赖 application/service:\n"
                        + String.join("\n", violations));
    }

    /**
     * 按需规则：{@code application/service}（含 {@code application/importexport/service}）下除
     * {@code *ApplicationService} 外的内部协作类与载体须声明为包私有（不得使用 {@code public} 修饰符）。
     *
     * @param javaSourceRoot Maven 主源码目录
     * @param basePackage 工程或限界上下文根包
     * @since 4.3.0
     */
    public static void assertApplicationServiceHelpersArePackagePrivate(
            Path javaSourceRoot, String basePackage) {
        Path root = javaSourceRoot.resolve(basePackage.replace('.', '/'));
        List<String> violations = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            violations.add("源码根目录不存在: " + root);
        } else {
            ClassLoader loader = resolveClassLoader();
            for (Path file : javaFiles(root, violations)) {
                String normalized = normalizePath(file);
                String fileName = file.getFileName().toString();
                if (!isApplicationServicePath(normalized) || fileName.endsWith("ApplicationService.java")) {
                    continue;
                }
                Class<?> type = loadClass(javaSourceRoot, file, loader, violations);
                if (type != null && Modifier.isPublic(type.getModifiers())) {
                    violations.add(relativePath(root, file) + " 应声明为包私有（仅 *ApplicationService 对外公开）");
                }
            }
        }
        assertTrue(violations.isEmpty(),
                () -> "application/service 下除 *ApplicationService 外的协作类与载体须声明为包私有:\n"
                        + String.join("\n", violations));
    }

    /**
     * 按需规则：{@code application/result}（含 {@code application/importexport/result}）下的读模型
     * 不得直接暴露 {@code domain.model.*} 领域聚合、实体、值对象或枚举（递归检查泛型参数、数组、通配符边界与嵌套类型）。
     *
     * @param javaSourceRoot Maven 主源码目录
     * @param basePackage 工程或限界上下文根包
     * @since 4.3.0
     */
    public static void assertResultsDoNotExposeDomainModels(Path javaSourceRoot, String basePackage) {
        Path root = javaSourceRoot.resolve(basePackage.replace('.', '/'));
        List<String> violations = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            violations.add("源码根目录不存在: " + root);
        } else {
            ClassLoader loader = resolveClassLoader();
            for (Path file : javaFiles(root, violations)) {
                String normalized = normalizePath(file);
                if (!normalized.contains("/application/result/")
                        && !normalized.contains("/application/importexport/result/")) {
                    continue;
                }
                Class<?> resultClass = loadClass(javaSourceRoot, file, loader, violations);
                if (resultClass != null) {
                    inspectResultClassFields(resultClass, relativePath(root, file), violations);
                }
            }
        }
        assertTrue(violations.isEmpty(),
                () -> "application/result 读模型不得直接暴露 domain.model.* 领域类型:\n"
                        + String.join("\n", violations));
    }

    private static void inspectResultClassFields(Class<?> type, String relativePath, List<String> violations) {
        for (Field field : type.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) || field.isSynthetic()) {
                continue;
            }
            if (containsDomainModelType(field.getGenericType())) {
                violations.add(relativePath
                        + "#" + type.getSimpleName() + "." + field.getName()
                        + " -> " + field.getGenericType().getTypeName());
            }
        }
        for (Class<?> nested : type.getDeclaredClasses()) {
            inspectResultClassFields(nested, relativePath, violations);
        }
    }

    private static Map<Class<?>, String> applicationPorts(
            Path javaSourceRoot, List<Path> sources, ClassLoader loader, List<String> violations) {
        Map<Class<?>, String> ports = new LinkedHashMap<>();
        for (Path file : sources) {
            String normalized = normalizePath(file);
            boolean isPortDir = (normalized.contains("/application/port/")
                    && !normalized.contains("/application/port/dto/"))
                    || (normalized.contains("/application/importexport/port/")
                    && !normalized.contains("/application/importexport/port/dto/"));
            if (!isPortDir) {
                continue;
            }
            Class<?> type = loadClass(javaSourceRoot, file, loader, violations);
            if (type != null && type.isInterface() && Modifier.isPublic(type.getModifiers())) {
                ports.put(type, type.getSimpleName());
            }
        }
        return ports;
    }

    private static boolean isPortImplementation(Class<?> candidate, Class<?> port) {
        if (port.isAssignableFrom(candidate) && !port.equals(candidate)) {
            return true;
        }
        for (Class<?> nested : candidate.getDeclaredClasses()) {
            if (isPortImplementation(nested, port)) {
                return true;
            }
        }
        return false;
    }

    private static void collectApplicationResultTypes(Type type, Set<String> resultTypes) {
        if (type instanceof Class<?> clazz) {
            if (clazz.isArray()) {
                collectApplicationResultTypes(clazz.getComponentType(), resultTypes);
                return;
            }
            String packageName = clazz.getPackageName();
            if (packageName.endsWith(".application.result")
                    || packageName.contains(".application.result.")
                    || packageName.endsWith(".application.importexport.result")
                    || packageName.contains(".application.importexport.result.")) {
                resultTypes.add(clazz.getName().substring(packageName.length() + 1).replace('$', '.'));
            }
            return;
        }
        if (type instanceof ParameterizedType parameterized) {
            collectApplicationResultTypes(parameterized.getRawType(), resultTypes);
            for (Type arg : parameterized.getActualTypeArguments()) {
                collectApplicationResultTypes(arg, resultTypes);
            }
            return;
        }
        if (type instanceof GenericArrayType arrayType) {
            collectApplicationResultTypes(arrayType.getGenericComponentType(), resultTypes);
            return;
        }
        if (type instanceof WildcardType wildcard) {
            for (Type bound : wildcard.getUpperBounds()) {
                collectApplicationResultTypes(bound, resultTypes);
            }
            for (Type bound : wildcard.getLowerBounds()) {
                collectApplicationResultTypes(bound, resultTypes);
            }
            return;
        }
        if (type instanceof TypeVariable<?> variable) {
            for (Type bound : variable.getBounds()) {
                collectApplicationResultTypes(bound, resultTypes);
            }
        }
    }

    private static boolean isApplicationContractPath(String normalizedPath) {
        return normalizedPath.contains("/application/command/")
                || normalizedPath.contains("/application/query/")
                || normalizedPath.contains("/application/result/")
                || normalizedPath.contains("/application/importexport/command/")
                || normalizedPath.contains("/application/importexport/query/")
                || normalizedPath.contains("/application/importexport/result/");
    }

    private static boolean isApplicationServicePath(String normalizedPath) {
        return normalizedPath.contains("/application/service/")
                || normalizedPath.contains("/application/importexport/service/");
    }

    private static String normalizePath(Path path) {
        return path.toString().replace('\\', '/');
    }

    private static String relativePath(Path root, Path file) {
        return normalizePath(root.relativize(file));
    }

    private static ClassLoader resolveClassLoader() {
        ClassLoader contextLoader = Thread.currentThread().getContextClassLoader();
        return contextLoader != null ? contextLoader : DddArchitectureAssertions.class.getClassLoader();
    }

    private static Class<?> loadClass(
            Path javaSourceRoot, Path file, ClassLoader loader, List<String> violations) {
        String relative = javaSourceRoot.relativize(file).toString().replace('\\', '/');
        String className = relative.substring(0, relative.length() - ".java".length()).replace('/', '.');
        try {
            return Class.forName(className, false, loader);
        } catch (ClassNotFoundException ex) {
            violations.add("无法加载类 " + className + "（请先编译对应源码）: " + ex.getMessage());
            return null;
        }
    }

    private static boolean isDataPackage(String normalizedPath) {
        return DATA_PACKAGE_SEGMENTS.stream().anyMatch(normalizedPath::contains);
    }

    private static boolean isCollaboratorType(Class<?> fieldType, Set<String> collaboratorSuffixes) {
        if (fieldType.isPrimitive() || fieldType.isArray()) {
            return false;
        }
        String simple = fieldType.getSimpleName();
        if (simple.isEmpty()) {
            return false;
        }
        for (String suffix : collaboratorSuffixes) {
            if (simple.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsDomainModelType(Type type) {
        if (type instanceof Class<?> clazz) {
            if (clazz.isArray()) {
                return containsDomainModelType(clazz.getComponentType());
            }
            return clazz.getName().contains(".domain.model.");
        }
        if (type instanceof ParameterizedType parameterized) {
            if (containsDomainModelType(parameterized.getRawType())) {
                return true;
            }
            for (Type arg : parameterized.getActualTypeArguments()) {
                if (containsDomainModelType(arg)) {
                    return true;
                }
            }
            return false;
        }
        if (type instanceof GenericArrayType arrayType) {
            return containsDomainModelType(arrayType.getGenericComponentType());
        }
        if (type instanceof WildcardType wildcard) {
            for (Type bound : wildcard.getUpperBounds()) {
                if (containsDomainModelType(bound)) {
                    return true;
                }
            }
            for (Type bound : wildcard.getLowerBounds()) {
                if (containsDomainModelType(bound)) {
                    return true;
                }
            }
            return false;
        }
        if (type instanceof TypeVariable<?> variable) {
            for (Type bound : variable.getBounds()) {
                if (containsDomainModelType(bound)) {
                    return true;
                }
            }
        }
        return false;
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
        List<Path> resultFiles = new ArrayList<>();
        resultFiles.addAll(javaFiles(boundedContext.resolve("application/result"), violations));
        resultFiles.addAll(javaFiles(boundedContext.resolve("application/importexport/result"), violations));
        for (Path file : resultFiles) {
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
            if (!typeName(file).endsWith("ApplicationService")) {
                continue;
            }
            String codeOnly = stripCommentsAndStrings(read(file, violations));
            Matcher matcher = RECORD_DECLARATION.matcher(codeOnly);
            while (matcher.find()) {
                if (!matcher.group(1).contains("private")) {
                    violations.add(file
                            + " ApplicationService 仅允许内嵌声明 private record 作为类内临时载体，禁止非 private 嵌套记录: "
                            + matcher.group(2));
                }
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
