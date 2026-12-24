package com.chaos.cli;

import com.chaos.codegen.naming.DefaultNamingStrategy;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * 11 种企业级工程与微服务脚手架生成器（供 {@code chaos create project|service|module} 调用）。
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ProjectScaffolder {

    private ProjectScaffolder() {
    }

    /**
     * 按脚手架参数生成标准化工程或子模块骨架。
     *
     * @param kind 创建粒度（{@code project} / {@code service} / {@code module}）
     * @param name 工程或模块名称（如 {@code billing-service}），须为 DNS-1123 label
     * @param groupId Maven GroupId
     * @param basePackage Java 根包名，须为合法 Java 包名
     * @param template 工程模板类型
     * @param outputRoot 输出父目录
     * @param dryRun 是否仅预览而不落盘
     * @return 生成的相对文件路径列表
     */
    public static List<String> scaffold(
            String kind,
            String name,
            String groupId,
            String basePackage,
            ProjectTemplateType template,
            Path outputRoot,
            boolean dryRun) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Project/module name must not be blank");
        }
        CliInputValidator.requireDnsLabel(name, "工程/模块名称");
        CliInputValidator.requireGroupId(groupId);
        CliInputValidator.requireJavaPackage(basePackage, "--package");
        Path projectDir = CliInputValidator.resolveWithin(outputRoot, name);
        List<String> created = new ArrayList<>();

        Path parentPom = outputRoot.resolve("pom.xml");
        if ("module".equalsIgnoreCase(kind) && isAggregatorPom(parentPom)) {
            ParentCoordinates parent = parseParentCoordinates(parentPom, groupId);
            write(projectDir, "pom.xml",
                    renderChildModulePom(parent.groupId(), parent.artifactId(), parent.version(), name, template),
                    dryRun, created);
            scaffoldJavaAndResources(projectDir, "", name, basePackage, template, dryRun, created);
            registerModuleInParentPom(parentPom, name, dryRun);
            return List.copyOf(created);
        }

        if (template == ProjectTemplateType.MICROSERVICE && !"module".equalsIgnoreCase(kind)) {
            String serviceModule = name + "-service";
            write(projectDir, "pom.xml", renderMultiModuleRootPom(groupId, name), dryRun, created);
            write(projectDir, name + "-api/pom.xml", renderApiModulePom(groupId, name), dryRun, created);
            write(projectDir, serviceModule + "/pom.xml",
                    renderChildModulePom(groupId, name, "0.1.0-SNAPSHOT", serviceModule, ProjectTemplateType.DDD),
                    dryRun, created);
            scaffoldJavaAndResources(projectDir.resolve(serviceModule), serviceModule + "/",
                    name, basePackage, ProjectTemplateType.DDD, dryRun, created);
            write(projectDir.resolve(serviceModule), "Dockerfile",
                    CloudNativeManifestGenerator.renderDockerfile(name, defaultPort(ProjectTemplateType.DDD)),
                    dryRun, created, serviceModule + "/");
            scaffoldDesignDocs(projectDir, name, ProjectTemplateType.MICROSERVICE, dryRun, created);
            return List.copyOf(created);
        }

        write(projectDir, "pom.xml", renderSingleServicePom(groupId, name, template), dryRun, created);
        scaffoldJavaAndResources(projectDir, "", name, basePackage, template, dryRun, created);
        String dockerfile = isNonWebWorker(template)
                ? CloudNativeManifestGenerator.renderWorkerDockerfile(name)
                : CloudNativeManifestGenerator.renderDockerfile(name, defaultPort(template));
        write(projectDir, "Dockerfile", dockerfile, dryRun, created);
        scaffoldDesignDocs(projectDir, name, template, dryRun, created);
        return List.copyOf(created);
    }

    private static boolean isNonWebWorker(ProjectTemplateType template) {
        return template == ProjectTemplateType.JOB_WORKER || template == ProjectTemplateType.MQ_CONSUMER;
    }

    private static boolean isAggregatorPom(Path pomFile) {
        if (!Files.isRegularFile(pomFile)) {
            return false;
        }
        try {
            Element project = parseXmlRoot(pomFile);
            String packaging = directChildText(project, "packaging");
            return "pom".equals(packaging) || directChild(project, "modules") != null;
        } catch (Exception ex) {
            return false;
        }
    }

    private static ParentCoordinates parseParentCoordinates(Path parentPom, String fallbackGroupId) {
        Element project = parseXmlRoot(parentPom);
        Element parentEl = directChild(project, "parent");
        String artifactId = directChildText(project, "artifactId");
        if (artifactId == null || artifactId.isBlank()) {
            throw new IllegalStateException("Parent pom.xml is missing <artifactId>: " + parentPom);
        }
        String groupId = directChildText(project, "groupId");
        if ((groupId == null || groupId.isBlank()) && parentEl != null) {
            groupId = directChildText(parentEl, "groupId");
        }
        if (groupId == null || groupId.isBlank()) {
            groupId = fallbackGroupId;
        }
        String version = directChildText(project, "version");
        if ((version == null || version.isBlank()) && parentEl != null) {
            version = directChildText(parentEl, "version");
        }
        if (version == null || version.isBlank()) {
            version = "0.1.0-SNAPSHOT";
        }
        return new ParentCoordinates(groupId, artifactId, version);
    }

    private static void registerModuleInParentPom(Path parentPom, String moduleName, boolean dryRun) {
        try {
            String xml = Files.readString(parentPom, StandardCharsets.UTF_8);
            Pattern existingModule = Pattern.compile(
                    "<module>\\s*" + Pattern.quote(moduleName) + "\\s*</module>");
            if (existingModule.matcher(xml).find()) {
                return;
            }
            String updated;
            Matcher closingModules = Pattern.compile("(?m)^([ \\t]*)</modules>").matcher(xml);
            Matcher emptyModules = Pattern.compile("(?m)^([ \\t]*)<modules\\s*/>").matcher(xml);
            Matcher closingProject = Pattern.compile("(?m)^([ \\t]*)</project>").matcher(xml);
            if (closingModules.find()) {
                String indent = closingModules.group(1);
                String entry = indent + "    <module>" + moduleName + "</module>\n" + indent + "</modules>";
                updated = closingModules.replaceFirst(Matcher.quoteReplacement(entry));
            } else if (emptyModules.find()) {
                String indent = emptyModules.group(1);
                String block = indent + "<modules>\n"
                        + indent + "    <module>" + moduleName + "</module>\n"
                        + indent + "</modules>";
                updated = emptyModules.replaceFirst(Matcher.quoteReplacement(block));
            } else if (closingProject.find()) {
                String block = "    <modules>\n"
                        + "        <module>" + moduleName + "</module>\n"
                        + "    </modules>\n"
                        + closingProject.group(1) + "</project>";
                updated = closingProject.replaceFirst(Matcher.quoteReplacement(block));
            } else {
                throw new IllegalStateException("Malformed parent pom.xml (missing </project>): " + parentPom);
            }
            if (!dryRun) {
                Files.writeString(parentPom, updated, StandardCharsets.UTF_8);
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to update parent pom.xml " + parentPom, ex);
        }
    }

    private static Element parseXmlRoot(Path xmlPath) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(false);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            return factory.newDocumentBuilder().parse(xmlPath.toFile()).getDocumentElement();
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to parse XML " + xmlPath, ex);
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

    private record ParentCoordinates(String groupId, String artifactId, String version) {
    }

    /**
     * 写入设计文档模板与 ADR 模板，使所有新工程按《设计文档规范》统一输出文档。
     *
     * <p>网关与授权服务器没有业务表和领域模型，只生成服务设计；其余模板生成全部五类设计文档。</p>
     */
    private static void scaffoldDesignDocs(
            Path projectDir, String name, ProjectTemplateType template, boolean dryRun, List<String> created) {
        boolean infrastructureOnly = template == ProjectTemplateType.GATEWAY
                || template == ProjectTemplateType.AUTH_SERVER;
        List<String> docs = infrastructureOnly ? List.of("service-design") : DesignDocTemplates.DESIGN_DOCS;
        for (String doc : docs) {
            write(projectDir, "docs/design/" + doc + ".md", DesignDocTemplates.load(doc), dryRun, created);
        }
        write(projectDir, "docs/adr/0000-adr-template.md", DesignDocTemplates.load("adr"), dryRun, created);
        write(projectDir, "docs/README.md", renderDocsReadme(name, docs), dryRun, created);
    }

    private static String renderDocsReadme(String name, List<String> docs) {
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(name).append(" 设计文档\n\n")
                .append("本目录按 Chaos Framework《设计文档规范》（框架文档 `standards/design-document-standards.md`）组织，")
                .append("编码前完成设计并评审，代码变更时在同一提交中同步更新。\n\n")
                .append("| 文档 | 说明 |\n| --- | --- |\n");
        for (String doc : docs) {
            sb.append("| [design/").append(doc).append(".md](design/").append(doc).append(".md) | ")
                    .append(describe(doc)).append(" |\n");
        }
        sb.append("| [adr/](adr/) | 架构决策记录：复制 `0000-adr-template.md` 为 `0001-<主题>.md` 后填写 |\n");
        return sb.toString();
    }

    private static String describe(String doc) {
        return switch (doc) {
            case "service-design" -> "服务设计：范围、架构风格、依赖、一致性、安全与可观测性";
            case "domain-model" -> "领域模型：通用语言、聚合与不变量、状态流转、领域事件";
            case "api-design" -> "接口设计：接口清单、请求响应、错误码";
            case "database-design" -> "数据库设计：表结构、索引、变更与回滚";
            case "event-design" -> "事件设计：集成事件、投递与消费保证、兼容性";
            default -> doc;
        };
    }

    private static void scaffoldJavaAndResources(
            Path moduleRoot,
            String prefix,
            String appName,
            String basePackage,
            ProjectTemplateType template,
            boolean dryRun,
            List<String> created) {
        String classPrefix = DefaultNamingStrategy.toPascalCase(appName);
        String javaDir = "src/main/java/" + basePackage.replace('.', '/');
        write(moduleRoot, javaDir + "/" + classPrefix + "Application.java",
                renderMainClass(basePackage, classPrefix + "Application"), dryRun, created, prefix);
        write(moduleRoot, "src/main/resources/application.yml",
                renderApplicationYml(appName, template), dryRun, created, prefix);
        write(moduleRoot, "src/main/resources/application-prod.yml",
                renderApplicationProdYml(template), dryRun, created, prefix);
        String testDir = "src/test/java/" + basePackage.replace('.', '/');
        write(moduleRoot, testDir + "/" + classPrefix + "ApplicationTests.java",
                renderApplicationTests(basePackage, classPrefix + "Application"), dryRun, created, prefix);
        write(moduleRoot, "src/test/resources/application-test.yml",
                renderApplicationTestYml(template), dryRun, created, prefix);

        if (template == ProjectTemplateType.DDD || template == ProjectTemplateType.MONOLITH
                || template == ProjectTemplateType.MULTI_TENANT) {
            write(moduleRoot, testDir + "/ArchitectureTest.java",
                    renderDddArchitectureTest(basePackage), dryRun, created, prefix);
        }
        if (template == ProjectTemplateType.LAYERED) {
            write(moduleRoot, testDir + "/ArchitectureTest.java",
                    renderLayeredArchitectureTest(basePackage), dryRun, created, prefix);
        }
        if (template == ProjectTemplateType.AUTH_SERVER) {
            write(moduleRoot, javaDir + "/identity/DevIdentityConfiguration.java",
                    renderDevIdentityConfiguration(basePackage), dryRun, created, prefix);
        }
        if (template == ProjectTemplateType.MULTI_TENANT) {
            write(moduleRoot, javaDir + "/infrastructure/config/DevTenantConfiguration.java",
                    renderDevTenantConfiguration(basePackage), dryRun, created, prefix);
        }
        if (template == ProjectTemplateType.JOB_WORKER) {
            write(moduleRoot, javaDir + "/job/SampleScheduledJob.java",
                    renderSampleJob(basePackage), dryRun, created, prefix);
        }
        if (template == ProjectTemplateType.MQ_CONSUMER) {
            write(moduleRoot, javaDir + "/messaging/DevMqConsumerConfiguration.java",
                    renderDevMqConsumerConfiguration(basePackage), dryRun, created, prefix);
            write(moduleRoot, javaDir + "/messaging/SampleEventConsumer.java",
                    renderSampleConsumer(basePackage), dryRun, created, prefix);
        }
    }

    private static String renderMultiModuleRootPom(String groupId, String name) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0"
                         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
                    <modelVersion>4.0.0</modelVersion>
                    <parent>
                        <groupId>com.chaos</groupId>
                        <artifactId>chaos-boot-parent</artifactId>
                        <version>%s</version>
                        <relativePath/>
                    </parent>
                    <groupId>%s</groupId>
                    <artifactId>%s</artifactId>
                    <version>0.1.0-SNAPSHOT</version>
                    <packaging>pom</packaging>
                    <modules>
                        <module>%s-api</module>
                        <module>%s-service</module>
                    </modules>
                </project>
                """.formatted(ChaosCliVersion.frameworkVersion(), groupId, name, name, name);
    }

    private static String renderApiModulePom(String groupId, String name) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0"
                         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
                    <modelVersion>4.0.0</modelVersion>
                    <parent>
                        <groupId>%s</groupId>
                        <artifactId>%s</artifactId>
                        <version>0.1.0-SNAPSHOT</version>
                    </parent>
                    <artifactId>%s-api</artifactId>
                    <dependencies>
                        <dependency>
                            <groupId>com.chaos</groupId>
                            <artifactId>chaos-core</artifactId>
                        </dependency>
                        <!-- 只用于编译 @FeignClient 契约；调用方通过 chaos-cloud-starter 获得 OpenFeign 运行时 -->
                        <dependency>
                            <groupId>org.springframework.cloud</groupId>
                            <artifactId>spring-cloud-starter-openfeign</artifactId>
                            <optional>true</optional>
                        </dependency>
                    </dependencies>
                </project>
                """.formatted(groupId, name, name);
    }

    private static String renderSingleServicePom(String groupId, String name, ProjectTemplateType template) {
        String parentBlock = """
                    <parent>
                        <groupId>com.chaos</groupId>
                        <artifactId>chaos-boot-parent</artifactId>
                        <version>%s</version>
                        <relativePath/>
                    </parent>
                    <groupId>%s</groupId>
                    <artifactId>%s</artifactId>
                    <version>0.1.0-SNAPSHOT</version>
                """.formatted(ChaosCliVersion.frameworkVersion(), groupId, name);
        return renderModulePomWithParent(parentBlock, template);
    }

    private static String renderChildModulePom(
            String parentGroupId,
            String parentArtifactId,
            String parentVersion,
            String moduleArtifactId,
            ProjectTemplateType template) {
        String parentBlock = """
                    <parent>
                        <groupId>%s</groupId>
                        <artifactId>%s</artifactId>
                        <version>%s</version>
                    </parent>
                    <artifactId>%s</artifactId>
                """.formatted(parentGroupId, parentArtifactId, parentVersion, moduleArtifactId);
        return renderModulePomWithParent(parentBlock, template);
    }

    private static String renderModulePomWithParent(String parentBlock, ProjectTemplateType template) {
        String starters = switch (template) {
            case GATEWAY -> """
                        <dependency>
                            <groupId>com.chaos</groupId>
                            <artifactId>chaos-gateway-starter</artifactId>
                        </dependency>
                        <dependency>
                            <groupId>com.chaos</groupId>
                            <artifactId>chaos-redis-starter</artifactId>
                        </dependency>
                    """;
            case AUTH_SERVER -> """
                        <dependency>
                            <groupId>com.chaos</groupId>
                            <artifactId>chaos-authorization-starter</artifactId>
                        </dependency>
                        <dependency>
                            <groupId>com.chaos</groupId>
                            <artifactId>chaos-redis-starter</artifactId>
                        </dependency>
                    """;
            case REACTIVE_SERVICE -> """
                        <dependency>
                            <groupId>com.chaos</groupId>
                            <artifactId>chaos-cloud-reactive-starter</artifactId>
                        </dependency>
                        <dependency>
                            <groupId>com.chaos</groupId>
                            <artifactId>chaos-redis-starter</artifactId>
                        </dependency>
                        <dependency>
                            <groupId>org.springframework.boot</groupId>
                            <artifactId>spring-boot-starter-data-redis-reactive</artifactId>
                        </dependency>
                        <dependency>
                            <groupId>io.micrometer</groupId>
                            <artifactId>micrometer-registry-prometheus</artifactId>
                        </dependency>
                    """;
            case JOB_WORKER -> """
                        <dependency>
                            <groupId>com.chaos</groupId>
                            <artifactId>chaos-application-starter</artifactId>
                        </dependency>
                        <dependency>
                            <groupId>com.chaos</groupId>
                            <artifactId>chaos-observability-starter</artifactId>
                        </dependency>
                        <dependency>
                            <groupId>com.chaos</groupId>
                            <artifactId>chaos-redis-starter</artifactId>
                        </dependency>
                    """;
            case MQ_CONSUMER -> """
                        <dependency>
                            <groupId>com.chaos</groupId>
                            <artifactId>chaos-application-starter</artifactId>
                        </dependency>
                        <dependency>
                            <groupId>com.chaos</groupId>
                            <artifactId>chaos-observability-starter</artifactId>
                        </dependency>
                        <dependency>
                            <groupId>com.chaos</groupId>
                            <artifactId>chaos-mq-starter</artifactId>
                        </dependency>
                        <dependency>
                            <groupId>org.springframework.kafka</groupId>
                            <artifactId>spring-kafka</artifactId>
                        </dependency>
                        <dependency>
                            <groupId>com.chaos</groupId>
                            <artifactId>chaos-redis-starter</artifactId>
                        </dependency>
                    """;
            default -> """
                        <dependency>
                            <groupId>com.chaos</groupId>
                            <artifactId>chaos-web-service-starter</artifactId>
                        </dependency>
                        <dependency>
                            <groupId>com.chaos</groupId>
                            <artifactId>chaos-mybatis-starter</artifactId>
                        </dependency>
                        <dependency>
                            <groupId>com.chaos</groupId>
                            <artifactId>chaos-redis-starter</artifactId>
                        </dependency>
                    """;
        };
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0"
                         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
                    <modelVersion>4.0.0</modelVersion>
                %s    <dependencies>
                %s        <dependency>
                            <groupId>org.springframework.boot</groupId>
                            <artifactId>spring-boot-starter-test</artifactId>
                            <scope>test</scope>
                        </dependency>
                        <dependency>
                            <groupId>com.chaos</groupId>
                            <artifactId>chaos-test-support</artifactId>
                            <scope>test</scope>
                        </dependency>
                %s    </dependencies>
                    <build>
                        <plugins>
                            <plugin>
                                <groupId>org.springframework.boot</groupId>
                                <artifactId>spring-boot-maven-plugin</artifactId>
                            </plugin>
                        </plugins>
                    </build>
                </project>
                """.formatted(parentBlock, starters, usesDatabase(template) ? """
                            <!-- 启动测试用内存数据库代替真实数据库，见 src/test/resources/application-test.yml -->
                            <dependency>
                                <groupId>com.h2database</groupId>
                                <artifactId>h2</artifactId>
                                <scope>test</scope>
                            </dependency>
                    """ : "");
    }

    private static String renderMainClass(String basePackage, String className) {
        return """
                package %s;

                import org.springframework.boot.SpringApplication;
                import org.springframework.boot.autoconfigure.SpringBootApplication;

                /**
                 * 服务启动入口。
                 *
                 * @author Michael
                 * @since 1.0.0
                 */
                @SpringBootApplication
                public class %s {

                    public static void main(String[] args) {
                        SpringApplication.run(%s.class, args);
                    }
                }
                """.formatted(basePackage, className, className);
    }

    /**
     * 按不同工程模板精准渲染开发环境配置。
     */
    private static String renderApplicationYml(String appName, ProjectTemplateType template) {
        if (template == ProjectTemplateType.MQ_CONSUMER) {
            return """
                    # Chaos Framework 应用基础配置（%s）
                    spring:
                      application:
                        name: %s
                      lifecycle:
                        timeout-per-shutdown-phase: 30s
                      kafka:
                        bootstrap-servers: ${KAFKA_BOOTSTRAP_SERVERS:localhost:9092}
                        consumer:
                          auto-offset-reset: earliest
                          key-deserializer: org.apache.kafka.common.serialization.StringDeserializer
                          value-deserializer: org.springframework.kafka.support.serializer.JsonDeserializer
                          properties:
                            spring.json.value.default.type: java.util.LinkedHashMap
                            spring.json.use.type.headers: false

                    chaos:
                      mq:
                        consumer:
                          # 幂等键 = 消费组 + topic + messageId；为空时取 spring.application.name
                          group: ""
                          # 只有这里列出的 topic 才会把消息头里的租户 / 用户还原到消费线程（支持 order.* 前缀）；
                          # 只列内部服务写入的 topic，外部系统可投递的 topic 不要列入
                          trusted-topics:
                            - sample-events
                      redis:
                        key-prefix: ${spring.application.name}
                    """.formatted(template.summary(), appName);
        }
        if (template == ProjectTemplateType.JOB_WORKER) {
            return """
                    # Chaos Framework 应用基础配置（%s）
                    spring:
                      application:
                        name: %s
                      lifecycle:
                        timeout-per-shutdown-phase: 30s

                    chaos:
                      job:
                        enabled: true
                        scheduling-enabled: true
                        lock:
                          key-prefix: "chaos:job:"
                      redis:
                        key-prefix: ${spring.application.name}
                    """.formatted(template.summary(), appName);
        }
        String header = """
                # Chaos Framework 应用基础配置（%s）
                server:
                  port: %d
                  shutdown: graceful

                """.formatted(template.summary(), defaultPort(template));
        return header + switch (template) {
            case GATEWAY -> """
                    spring:
                      application:
                        name: %s
                      lifecycle:
                        timeout-per-shutdown-phase: 30s
                      cloud:
                        gateway:
                          server:
                            webflux:
                              routes:
                                - id: demo-service
                                  uri: ${DEMO_SERVICE_URI:http://localhost:8081}
                                  predicates:
                                    - Path=/api/**
                      security:
                        oauth2:
                          resourceserver:
                            jwt:
                              jwk-set-uri: ${AUTH_SERVER_URI:http://localhost:9000}/oauth2/jwks
                              # 与授权服务器 chaos.authorization.issuer 一致；aud 默认是签发 token 的 client_id。
                              issuer-uri: ${AUTH_SERVER_URI:http://localhost:9000}
                              audiences:
                                - chaos-client

                    chaos:
                      gateway:
                        whitelist:
                          - /actuator/health/**
                    """.formatted(appName);
            case AUTH_SERVER -> """
                    spring:
                      application:
                        name: %s
                      lifecycle:
                        timeout-per-shutdown-phase: 30s

                    chaos:
                      authorization:
                        issuer: ${AUTH_SERVER_ISSUER:http://localhost:9000}
                        client:
                          registrations:
                            chaos-client:
                              # {noop} 明文密钥仅限本地；生产 profile 下会被生产安全检查阻断。
                              secret: "{noop}chaos-secret"
                    """.formatted(appName);
            case REACTIVE_SERVICE -> """
                    spring:
                      application:
                        name: %s
                      lifecycle:
                        timeout-per-shutdown-phase: 30s
                      security:
                        oauth2:
                          resourceserver:
                            jwt:
                              jwk-set-uri: ${AUTH_SERVER_URI:http://localhost:9000}/oauth2/jwks
                              issuer-uri: ${AUTH_SERVER_URI:http://localhost:9000}
                              audiences:
                                - chaos-client

                    management:
                      endpoints:
                        web:
                          exposure:
                            include: health,info,prometheus
                      endpoint:
                        health:
                          probes:
                            enabled: true

                    chaos:
                      web:
                        trace-enabled: true
                      security:
                        enabled: true
                        permit-all:
                          - /actuator/health/**
                          - /v3/api-docs/**
                          - /swagger-ui/**
                    """.formatted(appName);
            default -> """
                    spring:
                      application:
                        name: %s
                      lifecycle:
                        timeout-per-shutdown-phase: 30s
                      security:
                        oauth2:
                          resourceserver:
                            jwt:
                              # 授权服务器的 JWKS 地址；启动时不连接，首次验签时才拉取。
                              jwk-set-uri: ${AUTH_SERVER_URI:http://localhost:9000}/oauth2/jwks

                    chaos:
                      security:
                        # 未认证即可访问的路径；默认只放行 /actuator/health/**。
                        permit-all:
                          - /actuator/health/**
                          - /v3/api-docs/**
                          - /swagger-ui/**
                      tenant:
                        # 单租户服务默认关闭；SaaS 多租户服务开启并接入真实 TenantStatusProvider
                        enabled: %s
                    """.formatted(appName, template == ProjectTemplateType.MULTI_TENANT);
        };
    }

    /**
     * 按不同工程模板精准生成生产环境基线配置：
     * 全线统一采用 JWT + Redis 黑名单撤销体制，Web 类服务统一拆分内部管理端口 {@code 9090} 并启用优雅下线。
     */
    private static String renderApplicationProdYml(ProjectTemplateType template) {
        return switch (template) {
            case GATEWAY -> """
                    # 生产环境网关配置（JWT 验签 + Redis 黑名单撤销 + 独立内部管理端口 9090）
                    server:
                      shutdown: graceful

                    management:
                      server:
                        port: 9090

                    spring:
                      data:
                        redis:
                          host: ${REDIS_HOST}
                          port: ${REDIS_PORT:6379}
                          password: ${REDIS_PASSWORD:}
                      security:
                        oauth2:
                          resourceserver:
                            jwt:
                              issuer-uri: ${CHAOS_AUTH_ISSUER_URI}
                              jwk-set-uri: ${CHAOS_AUTH_JWK_SET_URI}
                              audiences:
                                - chaos-client

                    chaos:
                      production-safety:
                        fail-fast: true
                      gateway:
                        whitelist:
                          - /actuator/health/**
                        rate-limit:
                          enabled: true
                          default-permits-per-second: 200
                          skip-paths:
                            - /actuator/health/**
                          fail-open: true
                        tenant:
                          # 多租户场景注册真实 TenantStatusProvider Bean 后改为 true（未注册时生产安全检查会阻断）
                          enabled: false
                          fail-closed: true
                      redis:
                        key-prefix: ${spring.application.name}
                      web:
                        forwarding:
                          trusted-proxies:
                            - 10.0.0.0/8
                      security:
                        token:
                          type: jwt
                          jwt:
                            revocation-check-enabled: true
                    """;
            case AUTH_SERVER -> """
                    # 生产环境授权服务器配置（JWT 签发 + Redis 集群共享签名密钥与黑名单 + 独立内部管理端口 9090）
                    server:
                      shutdown: graceful

                    management:
                      server:
                        port: 9090

                    spring:
                      data:
                        redis:
                          host: ${REDIS_HOST}
                          port: ${REDIS_PORT:6379}
                          password: ${REDIS_PASSWORD:}

                    chaos:
                      production-safety:
                        fail-fast: true
                      authorization:
                        # 仅供内部管理端口抓取指标：Spring Security 对管理端口同样生效；拆分端口后业务端口不提供该地址（404）
                        permit-all-paths:
                          - /actuator/prometheus
                        issuer: ${CHAOS_AUTH_ISSUER_URI}
                        token:
                          type: jwt
                        jwk:
                          store-type: redis
                          # Redis 中的 JWK 私钥用 AES-256-GCM 加密（openssl rand -base64 32，所有实例相同，从 Secret 注入）；
                          # 不配置时私钥明文存放，能读 Redis 的人即可伪造任意 token。已有明文 JWKSet 需配合 redis-encryption-migrate 迁移。
                          redis-encryption-key: ${CHAOS_AUTHORIZATION_JWK_REDIS_ENCRYPTION_KEY}
                        client:
                          store-type: redis
                          registrations:
                            chaos-client:
                              client-id: ${CHAOS_CLIENT_ID:chaos-client}
                              # 必须由 Secret / Vault 注入真实 {bcrypt} 摘要，禁止硬编码占位摘要或明文口令
                              secret: ${CHAOS_CLIENT_SECRET_HASH}
                        kickout:
                          enabled: true
                          session-registry-type: redis
                        login-lock:
                          max-failures: 5
                          lock-duration: 15m
                    """;
            case REACTIVE_SERVICE -> """
                    # 生产环境响应式业务服务配置（JWT 验签 + Redis 黑名单撤销 + 独立内部管理端口 9090）
                    server:
                      shutdown: graceful

                    management:
                      server:
                        port: 9090

                    spring:
                      data:
                        redis:
                          host: ${REDIS_HOST}
                          port: ${REDIS_PORT:6379}
                          password: ${REDIS_PASSWORD:}
                      security:
                        oauth2:
                          resourceserver:
                            jwt:
                              issuer-uri: ${CHAOS_AUTH_ISSUER_URI}
                              jwk-set-uri: ${CHAOS_AUTH_JWK_SET_URI}
                              audiences:
                                - chaos-client

                    # 生产环境不暴露接口文档：接口清单与参数结构属于攻击面信息
                    springdoc:
                      api-docs:
                        enabled: false
                      swagger-ui:
                        enabled: false

                    chaos:
                      production-safety:
                        fail-fast: true
                      web:
                        forwarding:
                          trusted-proxies:
                            - 10.0.0.0/8
                        rate-limit:
                          key-prefix: "${spring.application.name}:ratelimit:"
                        idempotent:
                          key-prefix: "${spring.application.name}:idempotent:"
                      redis:
                        key-prefix: ${spring.application.name}
                      security:
                        enabled: true
                        token:
                          type: jwt
                          jwt:
                            revocation-check-enabled: true
                        permit-all:
                          - /actuator/health/**
                    """;
            case JOB_WORKER -> """
                    # 生产环境分布式任务执行器配置（基于 Redis 分布式锁保证多副本互斥调度）
                    spring:
                      data:
                        redis:
                          host: ${REDIS_HOST}
                          port: ${REDIS_PORT:6379}
                          password: ${REDIS_PASSWORD:}

                    chaos:
                      production-safety:
                        fail-fast: true
                      job:
                        enabled: true
                        scheduling-enabled: true
                        lock:
                          key-prefix: "chaos:job:"
                      redis:
                        key-prefix: ${spring.application.name}
                    """;
            case MQ_CONSUMER -> """
                    # 生产环境可靠消息消费服务配置（基于 Redis 幂等仓储实现跨实例消息去重）
                    spring:
                      data:
                        redis:
                          host: ${REDIS_HOST}
                          port: ${REDIS_PORT:6379}
                          password: ${REDIS_PASSWORD:}
                      kafka:
                        bootstrap-servers: ${KAFKA_BOOTSTRAP_SERVERS}

                    chaos:
                      production-safety:
                        fail-fast: true
                      mq:
                        consumer:
                          idempotent-enabled: true
                      redis:
                        key-prefix: ${spring.application.name}
                    """;
            default -> {
                boolean tenantEnabled = template == ProjectTemplateType.MULTI_TENANT;
                String tenantNotice = tenantEnabled
                        ? """
                          # 多租户生产要求：必须提供对接租户中心/数据库的真实 TenantStatusProvider Bean
                          # （开发态 DevTenantConfiguration 在 prod 下不会加载，未提供真实实现将阻断启动）
                        """
                        : "";
                yield """
                        # 生产环境安全基线配置（JWT 验签 + Redis 黑名单撤销 + 独立内部管理端口 9090）
                        server:
                          shutdown: graceful

                        management:
                          server:
                            port: 9090

                        spring:
                          # 生产数据库：生成的 pom 只在 test 范围引入 H2，上线前须在 pom 中加入数据库 JDBC 驱动
                          # （如 com.mysql:mysql-connector-j，runtime 范围），并按驱动调整 url
                          datasource:
                            url: ${DB_URL}
                            username: ${DB_USERNAME}
                            password: ${DB_PASSWORD}
                          data:
                            redis:
                              host: ${REDIS_HOST}
                              port: ${REDIS_PORT:6379}
                              password: ${REDIS_PASSWORD:}
                          security:
                            oauth2:
                              resourceserver:
                                jwt:
                                  issuer-uri: ${CHAOS_AUTH_ISSUER_URI}
                                  jwk-set-uri: ${CHAOS_AUTH_JWK_SET_URI}

                        # 生产环境不暴露接口文档：接口清单与参数结构属于攻击面信息
                        springdoc:
                          api-docs:
                            enabled: false
                          swagger-ui:
                            enabled: false

                        chaos:
                          production-safety:
                            fail-fast: true
                          web:
                            forwarding:
                              trusted-proxies:
                                - 10.0.0.0/8
                          security:
                            permit-all:
                              - /actuator/health/**
                              # 仅供内部管理端口抓取指标：Spring Security 对管理端口同样生效；拆分端口后业务端口不提供该地址（404）
                              - /actuator/prometheus
                            token:
                              type: jwt
                              jwt:
                                revocation-check-enabled: true
                          number:
                            store: redis
                          redis:
                            key-prefix: ${spring.application.name}
                        %s  tenant:
                            enabled: %s
                          mybatis:
                            tenant:
                              enabled: %s
                            data-scope:
                              enabled: false
                        """.formatted(tenantNotice, tenantEnabled, tenantEnabled);
            }
        };
    }

    private static String renderDddArchitectureTest(String basePackage) {
        return """
                package %s;

                import com.chaos.test.architecture.DddArchitectureAssertions;
                import java.nio.file.Path;
                import org.junit.jupiter.api.Test;

                /**
                 * DDD 架构分层与依赖方向守护测试。
                 *
                 * @author Michael
                 * @since 1.0.0
                 */
                class ArchitectureTest {

                    @Test
                    void shouldRespectDddLayerBoundaries() {
                        Path mainJava = Path.of("src/main/java");
                        DddArchitectureAssertions.assertLayeredArchitecture(mainJava, "%1$s");
                        DddArchitectureAssertions.assertApplicationPortsImplementedOnlyInInfrastructure(mainJava, "%1$s");
                        DddArchitectureAssertions.assertWritePortsDoNotAcceptApplicationResults(mainJava, "%1$s");
                        DddArchitectureAssertions.assertApplicationContractsDoNotDependOnServices(mainJava, "%1$s");
                        DddArchitectureAssertions.assertApplicationServiceHelpersArePackagePrivate(mainJava, "%1$s");
                        DddArchitectureAssertions.assertResultsDoNotExposeDomainModels(mainJava, "%1$s");
                    }
                }
                """.formatted(basePackage);
    }

    private static String renderLayeredArchitectureTest(String basePackage) {
        return """
                package %s;

                import com.chaos.test.architecture.LayeredArchitectureAssertions;
                import java.nio.file.Path;
                import org.junit.jupiter.api.Test;

                /**
                 * 传统四层（{@code LAYERED}）架构职责与命名边界守护测试。
                 *
                 * @author Michael
                 * @since 1.0.0
                 */
                class ArchitectureTest {

                    @Test
                    void shouldRespectFourTierLayeredConventions() {
                        LayeredArchitectureAssertions.assertFourTierStructure(
                                Path.of("src/main/java"), "%s");
                    }
                }
                """.formatted(basePackage, basePackage);
    }

    private static String renderDevIdentityConfiguration(String basePackage) {
        return """
                package %s.identity;

                import com.chaos.authorization.core.ChaosAuthorizationUserService;
                import com.chaos.security.api.auth.LoginUser;
                import java.util.Optional;
                import java.util.Set;
                import org.springframework.context.annotation.Bean;
                import org.springframework.context.annotation.Configuration;
                import org.springframework.context.annotation.Profile;
                import org.springframework.core.env.Environment;
                import org.springframework.security.authentication.BadCredentialsException;

                /**
                 * 开发与测试环境身份适配（内置演示账号，便于本地联调网关与业务服务）。
                 *
                 * <p>正式上线请提供对接用户中心的 {@link ChaosAuthorizationUserService} 实现；
                 * 本类在 {@code prod / production / prd} profile 下不会加载，杜绝开发演示账号流入生产。</p>
                 *
                 * @author Michael
                 * @since 1.0.0
                 */
                @Configuration(proxyBeanMethods = false)
                @Profile("!prod & !production & !prd")
                public class DevIdentityConfiguration {

                    /**
                     * 注册开发态演示账号认证服务。
                     *
                     * @param environment Spring 环境属性
                     * @return 开发态用户认证服务
                     */
                    @Bean
                    public ChaosAuthorizationUserService devAuthorizationUserService(Environment environment) {
                        String username = environment.getProperty("dev.admin-username", "admin");
                        String password = environment.getProperty("dev.admin-password", "admin123");
                        LoginUser admin = new LoginUser(
                                "10001", username, "tenant-a", Set.of("admin"), Set.of("demo:read", "demo:write"));
                        return new ChaosAuthorizationUserService() {
                            @Override
                            public LoginUser authenticateByUsername(String inputUsername, String inputPassword) {
                                if (username.equals(inputUsername) && password.equals(inputPassword)) {
                                    return admin;
                                }
                                throw new BadCredentialsException("用户名或密码错误");
                            }

                            @Override
                            public LoginUser loadByMobile(String mobile) {
                                throw new BadCredentialsException("开发环境未开启短信验证码登录");
                            }

                            /**
                             * 刷新令牌时重新读取用户，使角色权限变更生效；用户已不存在或被禁用时抛出认证异常拒绝刷新。
                             */
                            @Override
                            public Optional<LoginUser> loadByUserId(String tenantId, String userId) {
                                if (admin.userId().equals(userId) && admin.tenantId().equals(tenantId)) {
                                    return Optional.of(admin);
                                }
                                throw new BadCredentialsException("用户不存在或已停用");
                            }
                        };
                    }
                }
                """.formatted(basePackage);
    }

    private static String renderDevTenantConfiguration(String basePackage) {
        return """
                package %s.infrastructure.config;

                import com.chaos.tenant.TenantDescriptor;
                import com.chaos.tenant.TenantIsolationMode;
                import com.chaos.tenant.TenantPlan;
                import com.chaos.tenant.TenantStatus;
                import com.chaos.tenant.TenantStatusProvider;
                import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
                import org.springframework.context.annotation.Bean;
                import org.springframework.context.annotation.Configuration;
                import org.springframework.context.annotation.Profile;

                /**
                 * 开发与测试环境租户状态提供者示例。
                 *
                 * <p>生产环境（{@code prod / production / prd}）本类不会加载；生产部署时必须提供对接真实租户中心、
                 * 数据库或 Redis 缓存的 {@link TenantStatusProvider} Bean，否则生产安全检查会阻断启动。</p>
                 *
                 * @author Michael
                 * @since 1.0.0
                 */
                @Configuration(proxyBeanMethods = false)
                @Profile("!prod & !production & !prd")
                public class DevTenantConfiguration {

                    /**
                     * 注册开发态内存租户状态提供者（演示激活租户与冻结租户拦截）。
                     *
                     * @return 开发态租户状态提供者
                     */
                    @Bean
                    @ConditionalOnMissingBean(TenantStatusProvider.class)
                    public TenantStatusProvider devTenantStatusProvider() {
                        return tenantId -> switch (tenantId) {
                            case "tenant-default", "tenant-a", "tenant-b" -> new TenantDescriptor(
                                    tenantId,
                                    TenantStatus.ACTIVE,
                                    TenantPlan.empty(),
                                    TenantIsolationMode.SHARED_SCHEMA);
                            case "tenant-frozen" -> new TenantDescriptor(
                                    tenantId,
                                    TenantStatus.FROZEN,
                                    TenantPlan.empty(),
                                    TenantIsolationMode.SHARED_SCHEMA);
                            default -> TenantDescriptor.unknown(tenantId);
                        };
                    }
                }
                """.formatted(basePackage);
    }

    private static String renderDevMqConsumerConfiguration(String basePackage) {
        return """
                package %s.messaging;

                import com.chaos.core.idempotent.IdempotentRepository;
                import com.chaos.core.idempotent.support.InMemoryIdempotentRepository;
                import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
                import org.springframework.context.annotation.Bean;
                import org.springframework.context.annotation.Configuration;
                import org.springframework.context.annotation.Profile;

                /**
                 * 开发与测试环境消费幂等兜底配置。
                 *
                 * <p>本机或单测未启动 Redis 时回退至内存幂等仓储；生产环境（{@code prod / production / prd}）
                 * 不加载本类，强制使用 {@code chaos-redis-starter} 注册的分布式 Redis 幂等仓储。</p>
                 *
                 * @author Michael
                 * @since 1.0.0
                 */
                @Configuration(proxyBeanMethods = false)
                @Profile("!prod & !production & !prd")
                public class DevMqConsumerConfiguration {

                    /**
                     * 注册开发态内存幂等仓储兜底 Bean。
                     *
                     * @return 内存幂等仓储
                     */
                    @Bean
                    @ConditionalOnMissingBean(IdempotentRepository.class)
                    public IdempotentRepository devIdempotentRepository() {
                        return new InMemoryIdempotentRepository();
                    }
                }
                """.formatted(basePackage);
    }

    private static String renderSampleJob(String basePackage) {
        return """
                package %s.job;

                import com.chaos.service.job.DistributedJobRunner;
                import org.springframework.scheduling.annotation.Scheduled;
                import org.springframework.stereotype.Component;

                /**
                 * 分布式互斥定时任务示例。
                 *
                 * @author Michael
                 * @since 1.0.0
                 */
                @Component
                public class SampleScheduledJob {

                    private final DistributedJobRunner distributedJobRunner;

                    public SampleScheduledJob(DistributedJobRunner distributedJobRunner) {
                        this.distributedJobRunner = distributedJobRunner;
                    }

                    @Scheduled(cron = "0 0/5 * * * ?")
                    public void executePeriodicCleanup() {
                        distributedJobRunner.run("sample-periodic-cleanup", context -> {
                            // 在此编写具备跨实例互斥与独立 traceId 的任务逻辑
                        });
                    }
                }
                """.formatted(basePackage);
    }

    private static boolean usesDatabase(ProjectTemplateType template) {
        return template != ProjectTemplateType.GATEWAY
                && template != ProjectTemplateType.AUTH_SERVER
                && template != ProjectTemplateType.REACTIVE_SERVICE
                && template != ProjectTemplateType.JOB_WORKER
                && template != ProjectTemplateType.MQ_CONSUMER;
    }

    private static String renderApplicationTests(String basePackage, String applicationClass) {
        return """
                package %s;

                import org.junit.jupiter.api.Test;
                import org.springframework.boot.test.context.SpringBootTest;
                import org.springframework.test.context.ActiveProfiles;

                /**
                 * 应用上下文启动测试：验证依赖、自动装配与配置能组成一个可启动的应用。
                 *
                 * <p>使用 {@code test} profile（src/test/resources/application-test.yml）去掉 Redis、数据库、MQ 等外部依赖，
                 * 不需要本机启动中间件；与真实中间件的集成在 {@code *IT} 集成测试中验证。</p>
                 *
                 * @author Michael
                 * @since 1.0.0
                 */
                @SpringBootTest(classes = %s.class)
                @ActiveProfiles("test")
                class %sTests {

                    @Test
                    void contextLoads() {
                    }
                }
                """.formatted(basePackage, applicationClass, applicationClass);
    }

    private static String renderApplicationTestYml(ProjectTemplateType template) {
        StringBuilder yml = new StringBuilder("""
                # 启动测试专用配置：去掉外部中间件，框架回退到开发默认实现（内存限流、内存幂等等）。
                spring:
                  autoconfigure:
                    exclude:
                      - org.redisson.spring.starter.RedissonAutoConfigurationV4
                      - org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration
                      - org.springframework.boot.data.redis.autoconfigure.DataRedisReactiveAutoConfiguration
                      - org.springframework.boot.data.redis.autoconfigure.DataRedisRepositoriesAutoConfiguration
                """);
        if (usesDatabase(template)) {
            yml.append("""
                      datasource:
                        url: jdbc:h2:mem:test;MODE=MySQL;DB_CLOSE_DELAY=-1
                        driver-class-name: org.h2.Driver
                        username: sa
                        password: ""
                    """);
        }
        if (template == ProjectTemplateType.MQ_CONSUMER) {
            yml.append("""
                      kafka:
                        listener:
                          # 不连接 Kafka；消费逻辑用单元测试覆盖
                          auto-startup: false
                    """);
        }
        if (template == ProjectTemplateType.JOB_WORKER) {
            yml.append("""

                    chaos:
                      job:
                        scheduling-enabled: false
                    """);
        }
        return yml.toString();
    }

    private static String renderSampleConsumer(String basePackage) {
        return """
                package %s.messaging;

                import com.chaos.mq.consumer.ReliableMessageConsumerFactory;
                import com.chaos.mq.kafka.KafkaMessageConsumerAdapter;
                import java.util.Map;
                import org.apache.kafka.clients.consumer.ConsumerRecord;
                import org.slf4j.Logger;
                import org.slf4j.LoggerFactory;
                import org.springframework.kafka.annotation.KafkaListener;
                import org.springframework.stereotype.Component;

                /**
                 * 示例事件消费者：Kafka 消息还原为框架消息信封，恢复上游 trace / 租户 / 用户上下文，并按消息 ID 幂等去重。
                 *
                 * <p>消费失败时抛出异常，由 Kafka 容器的错误处理器重试；不要吞掉异常，否则消息会被提交 offset 而丢失。</p>
                 *
                 * @author Michael
                 * @since 1.0.0
                 */
                @Component
                public class SampleEventConsumer {

                    private static final Logger LOGGER = LoggerFactory.getLogger(SampleEventConsumer.class);

                    private final KafkaMessageConsumerAdapter<Map<String, Object>> adapter;

                    /**
                     * 创建示例消费者。
                     *
                     * @param reliableMessageConsumerFactory 可靠消费者工厂，消费组与幂等窗口由 chaos.mq.consumer.* 配置
                     */
                    public SampleEventConsumer(ReliableMessageConsumerFactory reliableMessageConsumerFactory) {
                        this.adapter = new KafkaMessageConsumerAdapter<>(reliableMessageConsumerFactory.wrap(
                                envelope -> LOGGER.info("sample event consumed, messageId={}", envelope.messageId())));
                    }

                    /**
                     * 监听示例 topic。
                     *
                     * @param record Kafka 消息
                     */
                    @KafkaListener(topics = "sample-events", groupId = "${spring.application.name}")
                    public void onMessage(ConsumerRecord<String, Map<String, Object>> record) {
                        adapter.onMessage(record);
                    }
                }
                """.formatted(basePackage);
    }

    private static int defaultPort(ProjectTemplateType template) {
        return switch (template) {
            case GATEWAY -> 8080;
            case AUTH_SERVER -> 9000;
            default -> 8081;
        };
    }

    private static void write(Path root, String rel, String content, boolean dryRun, List<String> out) {
        write(root, rel, content, dryRun, out, "");
    }

    private static void write(
            Path root, String rel, String content, boolean dryRun, List<String> out, String prefix) {
        out.add(prefix + rel);
        if (!dryRun) {
            try {
                Path target = CliInputValidator.resolveWithin(root, rel);
                if (target.getParent() != null) {
                    Files.createDirectories(target.getParent());
                }
                Files.writeString(target, content, StandardCharsets.UTF_8);
            } catch (IOException ex) {
                throw new IllegalStateException("Failed to scaffold file " + rel, ex);
            }
        }
    }
}
