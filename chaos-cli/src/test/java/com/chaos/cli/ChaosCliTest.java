package com.chaos.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link ChaosCli} 全部子命令（create / generate / doctor）端到端单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class ChaosCliTest {

    @TempDir
    Path tempDir;

    @Test
    void helpOrOptionInPlaceOfNameShouldNotCreateAnything() throws Exception {
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();

        assertThat(ChaosCli.execute(new String[]{"create", "project", "--help"}, new PrintWriter(out),
                new PrintWriter(err))).isZero();
        assertThat(out.toString()).contains("用法: chaos create");
        assertThat(ChaosCli.execute(new String[]{"create", "project", "--template", "ddd", "--output",
                tempDir.toString()}, new PrintWriter(out), new PrintWriter(err))).isEqualTo(1);
        assertThat(err.toString()).contains("缺少名称");
        try (var entries = Files.list(tempDir)) {
            assertThat(entries).isEmpty();
        }
    }

    @Test
    void shouldScaffoldAllKeyProjectTemplatesAndPassDoctorCheck() throws Exception {
        assertThat(ProjectTemplateType.values()).hasSize(11);
        for (ProjectTemplateType template : ProjectTemplateType.values()) {
            String tpl = template.cliName();
            StringWriter out = new StringWriter();
            StringWriter err = new StringWriter();
            int exit = ChaosCli.execute(new String[]{
                    "create", "project", "demo-" + tpl,
                    "--template", tpl,
                    "--group-id", "com.acme",
                    "--output", tempDir.toString()
            }, new PrintWriter(out), new PrintWriter(err));

            assertThat(exit).as("template=%s err=%s", tpl, err).isZero();
            Path createdDir = tempDir.resolve("demo-" + tpl);
            assertThat(createdDir.resolve("pom.xml")).exists();
            assertThat(Files.readString(createdDir.resolve("pom.xml"), StandardCharsets.UTF_8))
                    .contains("<version>" + ChaosCliVersion.frameworkVersion() + "</version>");

            boolean infrastructureOnly = template == ProjectTemplateType.GATEWAY
                    || template == ProjectTemplateType.AUTH_SERVER;
            assertThat(createdDir.resolve("docs/design/service-design.md")).exists();
            assertThat(createdDir.resolve("docs/adr/0000-adr-template.md")).exists();
            assertThat(createdDir.resolve("docs/design/api-design.md").toFile().exists()).isEqualTo(!infrastructureOnly);
            assertThat(Files.readString(createdDir.resolve("docs/design/service-design.md"), StandardCharsets.UTF_8))
                    .isEqualTo(DesignDocTemplates.load("service-design"))
                    .startsWith("# <服务名> 服务设计");

            Path moduleRoot = template == ProjectTemplateType.MICROSERVICE
                    ? createdDir.resolve("demo-" + tpl + "-service")
                    : createdDir;
            String executablePom = Files.readString(moduleRoot.resolve("pom.xml"), StandardCharsets.UTF_8);
            assertThat(executablePom)
                    .as("executable pom of %s must declare spring-boot-maven-plugin for fat-jar repackage", tpl)
                    .contains("<artifactId>spring-boot-maven-plugin</artifactId>");
            if (template == ProjectTemplateType.MICROSERVICE) {
                assertThat(createdDir.resolve("Dockerfile")).doesNotExist();
                assertThat(Files.readString(createdDir.resolve("demo-" + tpl + "-api/pom.xml"), StandardCharsets.UTF_8))
                        .doesNotContain("spring-boot-maven-plugin");
            }

            Path dockerfilePath = moduleRoot.resolve("Dockerfile");
            assertThat(dockerfilePath).exists();
            String dockerfile = Files.readString(dockerfilePath, StandardCharsets.UTF_8);
            assertThat(dockerfile).contains("extract --layers").contains("10001");
            if (template == ProjectTemplateType.JOB_WORKER || template == ProjectTemplateType.MQ_CONSUMER) {
                assertThat(dockerfile)
                        .doesNotContain("EXPOSE")
                        .doesNotContain("/actuator/health/readiness")
                        .contains("pgrep");
            } else {
                int expectedPort = switch (template) {
                    case GATEWAY -> 8080;
                    case AUTH_SERVER -> 9000;
                    default -> 8081;
                };
                assertThat(dockerfile)
                        .contains("EXPOSE " + expectedPort + " 9090")
                        .contains("MANAGEMENT_PORT=9090")
                        .contains("/actuator/health/readiness");
            }

            String prodYml = Files.readString(
                    moduleRoot.resolve("src/main/resources/application-prod.yml"), StandardCharsets.UTF_8);
            assertThat(prodYml)
                    .doesNotContain("replaceWithRealBcryptDigest")
                    .doesNotContain("auth.example.internal");

            if (template == ProjectTemplateType.GATEWAY
                    || template == ProjectTemplateType.AUTH_SERVER
                    || template == ProjectTemplateType.REACTIVE_SERVICE
                    || template == ProjectTemplateType.JOB_WORKER
                    || template == ProjectTemplateType.MQ_CONSUMER) {
                assertThat(prodYml).as("non-mybatis template %s should not emit chaos.mybatis", tpl)
                        .doesNotContain("mybatis:");
            } else {
                assertThat(prodYml)
                        .contains("mybatis:")
                        .contains("url: ${DB_URL}")
                        .contains("springdoc:\n  api-docs:\n    enabled: false\n  swagger-ui:\n    enabled: false")
                        .contains("mysql-connector-j")
                        .contains("type: jwt")
                        .contains("revocation-check-enabled: true")
                        .contains("port: 9090")
                        .contains("shutdown: graceful");
            }
            if (template == ProjectTemplateType.GATEWAY) {
                assertThat(prodYml)
                        .contains("type: jwt")
                        .contains("revocation-check-enabled: true")
                        .contains("port: 9090")
                        .contains("shutdown: graceful")
                        .contains("enabled: true")
                        .doesNotContain("\n  tenant:\n");
            }
            if (template == ProjectTemplateType.AUTH_SERVER) {
                assertThat(prodYml)
                        .contains("type: jwt")
                        .contains("store-type: redis")
                        .contains("redis-encryption-key: ${CHAOS_AUTHORIZATION_JWK_REDIS_ENCRYPTION_KEY}")
                        .contains("port: 9090")
                        .contains("shutdown: graceful");
                assertThat(createdDir.resolve(
                        "src/main/java/com/acme/demoauthserver/identity/DevIdentityConfiguration.java")).exists();
            }
            if (template == ProjectTemplateType.REACTIVE_SERVICE) {
                assertThat(executablePom)
                        .contains("chaos-cloud-reactive-starter")
                        .contains("chaos-redis-starter");
                assertThat(prodYml)
                        .contains("type: jwt")
                        .contains("revocation-check-enabled: true")
                        .contains("port: 9090")
                        .contains("shutdown: graceful")
                        .contains("springdoc:\n  api-docs:\n    enabled: false\n  swagger-ui:\n    enabled: false");
            }
            if (template == ProjectTemplateType.MQ_CONSUMER) {
                assertThat(Files.readString(
                        moduleRoot.resolve("src/main/resources/application.yml"), StandardCharsets.UTF_8))
                        .contains("trusted-topics:\n        - sample-events");
            }
            if (template == ProjectTemplateType.MQ_CONSUMER || template == ProjectTemplateType.JOB_WORKER) {
                assertThat(executablePom)
                        .contains("chaos-application-starter")
                        .doesNotContain("chaos-web-service-starter");
            }
            if (template == ProjectTemplateType.MULTI_TENANT) {
                assertThat(createdDir.resolve(
                        "src/main/java/com/acme/demomultitenant/infrastructure/config/DevTenantConfiguration.java")).exists();
            }
            if (template == ProjectTemplateType.LAYERED) {
                String archTest = Files.readString(
                        createdDir.resolve("src/test/java/com/acme/demolayered/ArchitectureTest.java"),
                        StandardCharsets.UTF_8);
                assertThat(archTest).contains("LayeredArchitectureAssertions.assertFourTierStructure");
            }

            StringWriter docOut = new StringWriter();
            StringWriter docErr = new StringWriter();
            int docExit = ChaosCli.execute(new String[]{"doctor", "--dir", createdDir.toString()},
                    new PrintWriter(docOut), new PrintWriter(docErr));
            assertThat(docExit).as("doctor on %s: %s", tpl, docErr).isZero();
        }
    }

    @Test
    void createModuleShouldInheritParentPomOmitRootArtifactsAndIdempotentlyRegisterModule() throws Exception {
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();

        assertThat(ChaosCli.execute(new String[]{
                "create", "project", "mall-platform",
                "--template", "microservice",
                "--group-id", "com.acme.mall",
                "--output", tempDir.toString()
        }, new PrintWriter(out), new PrintWriter(err))).isZero();

        Path parentDir = tempDir.resolve("mall-platform");
        assertThat(ChaosCli.execute(new String[]{
                "create", "module", "mall-worker",
                "--template", "job-worker",
                "--package", "com.acme.mall.worker",
                "--output", parentDir.toString()
        }, new PrintWriter(out), new PrintWriter(err))).isZero();

        Path childDir = parentDir.resolve("mall-worker");
        assertThat(childDir.resolve("pom.xml")).exists();
        assertThat(childDir.resolve("Dockerfile")).doesNotExist();
        assertThat(childDir.resolve("docs")).doesNotExist();

        String childPom = Files.readString(childDir.resolve("pom.xml"), StandardCharsets.UTF_8);
        assertThat(childPom)
                .contains("<artifactId>mall-platform</artifactId>")
                .contains("<groupId>com.acme.mall</groupId>")
                .contains("<artifactId>mall-worker</artifactId>")
                .contains("<artifactId>spring-boot-maven-plugin</artifactId>")
                .doesNotContain("chaos-boot-parent");

        String parentPomAfterFirst = Files.readString(parentDir.resolve("pom.xml"), StandardCharsets.UTF_8);
        assertThat(parentPomAfterFirst).contains("<module>mall-worker</module>");

        // 重复执行同一子模块注册应保持幂等，不产生重复 <module> 条目
        ProjectScaffolder.scaffold(
                "module", "mall-worker", "com.acme.mall", "com.acme.mall.worker",
                ProjectTemplateType.JOB_WORKER, parentDir, false);
        String parentPomAfterSecond = Files.readString(parentDir.resolve("pom.xml"), StandardCharsets.UTF_8);
        assertThat(parentPomAfterSecond).isEqualTo(parentPomAfterFirst);

        assertThat(ProjectDoctor.inspect(parentDir)).isEmpty();
    }

    @Test
    void projectDoctorShouldDetectDependencyAndProductionSafetyViolations() throws Exception {
        Path badProject = tempDir.resolve("bad-project");
        Files.createDirectories(badProject.resolve("bad-sub/src/main/resources"));
        Files.writeString(badProject.resolve("pom.xml"), """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modelVersion>4.0.0</modelVersion>
                    <parent>
                        <groupId>com.chaos</groupId>
                        <artifactId>chaos-boot-parent</artifactId>
                        <version>1.0.0</version>
                    </parent>
                    <groupId>com.acme</groupId>
                    <artifactId>bad-project</artifactId>
                    <version>0.1.0-SNAPSHOT</version>
                    <packaging>pom</packaging>
                    <modules>
                        <module>bad-sub</module>
                    </modules>
                </project>
                """, StandardCharsets.UTF_8);

        Files.writeString(badProject.resolve("bad-sub/pom.xml"), """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modelVersion>4.0.0</modelVersion>
                    <parent>
                        <groupId>com.acme</groupId>
                        <artifactId>bad-project</artifactId>
                        <version>0.1.0-SNAPSHOT</version>
                    </parent>
                    <artifactId>bad-sub</artifactId>
                    <dependencies>
                        <dependency>
                            <groupId>com.chaos</groupId>
                            <artifactId>chaos-autoconfigure</artifactId>
                        </dependency>
                        <dependency>
                            <groupId>com.chaos</groupId>
                            <artifactId>chaos-test-support</artifactId>
                        </dependency>
                        <dependency>
                            <groupId>com.google.guava</groupId>
                            <artifactId>guava</artifactId>
                            <version>33.0.0-jre</version>
                        </dependency>
                    </dependencies>
                </project>
                """, StandardCharsets.UTF_8);

        Files.writeString(badProject.resolve("bad-sub/src/main/resources/application-prod.yml"), """
                chaos:
                  production-safety:
                    fail-fast: false
                    allow-unsafe-defaults: true
                  authorization:
                    issuer: http://localhost:9000
                    client:
                      registrations:
                        demo:
                          secret: "{noop}123456"
                        placeholder:
                          secret: "{bcrypt}$2a$10$replaceWithRealBcryptDigestInSecretStore"
                """, StandardCharsets.UTF_8);

        List<String> issues = ProjectDoctor.inspect(badProject);
        assertThat(issues)
                .anyMatch(msg -> msg.contains("chaos-autoconfigure"))
                .anyMatch(msg -> msg.contains("chaos-test-support"))
                .anyMatch(msg -> msg.contains("硬编码版本号 33.0.0-jre"))
                .anyMatch(msg -> msg.contains("allow-unsafe-defaults=true"))
                .anyMatch(msg -> msg.contains("fail-fast=false"))
                .anyMatch(msg -> msg.contains("replaceWithRealBcryptDigest"))
                .anyMatch(msg -> msg.contains("{noop}"))
                .anyMatch(msg -> msg.contains("localhost"));
    }

    @Test
    void versionCommandShouldReportBuildVersion() {
        StringWriter out = new StringWriter();

        int exit = ChaosCli.execute(new String[]{"version"}, new PrintWriter(out), new PrintWriter(new StringWriter()));

        assertThat(exit).isZero();
        assertThat(ChaosCliVersion.frameworkVersion()).matches("\\d+\\.\\d+\\.\\d+.*");
        assertThat(out.toString()).contains("Chaos Framework CLI " + ChaosCliVersion.frameworkVersion());
    }

    @Test
    void shouldGenerateCrudApiDockerAndK8sViaCliCommands() throws Exception {
        Path sqlFile = tempDir.resolve("schema.sql");
        Files.writeString(sqlFile, """
                CREATE TABLE t_invoice (
                    id BIGINT PRIMARY KEY COMMENT '发票ID',
                    invoice_no VARCHAR(64) NOT NULL COMMENT '发票号',
                    amount DECIMAL(18,2) NOT NULL COMMENT '开票金额'
                ) COMMENT='电子发票';
                """, StandardCharsets.UTF_8);

        Path outDir = tempDir.resolve("invoice-service");
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();

        assertThat(ChaosCli.execute(new String[]{
                "generate", "crud",
                "--sql", sqlFile.toString(),
                "--package", "com.acme.invoice",
                "--style", "ddd",
                "--output", outDir.toString(),
                "--diff"
        }, new PrintWriter(out), new PrintWriter(err))).isZero();
        assertThat(out.toString()).contains("Invoice.java");
        assertThat(outDir.resolve("src/main/java/com/acme/invoice/domain/model/invoice/Invoice.java")).exists();

        assertThat(ChaosCli.execute(new String[]{
                "generate", "api",
                "--sql", sqlFile.toString(),
                "--package", "com.acme.invoice",
                "--service-name", "billing-service",
                "--output", outDir.toString()
        }, new PrintWriter(out), new PrintWriter(err))).isZero();
        Path apiClient = outDir.resolve("src/main/java/com/acme/invoice/api/client/InvoiceApiClient.java");
        assertThat(Files.readString(apiClient))
                .contains("@FeignClient(name = \"billing-service\"")
                .contains("InvoiceDTO getById(");
        assertThat(outDir.resolve("src/main/java/com/acme/invoice/api/dto/InvoiceDTO.java")).exists();

        assertThat(ChaosCli.execute(new String[]{
                "generate", "docker", "--name", "invoice-service", "--port", "8085", "--output", outDir.toString()
        }, new PrintWriter(out), new PrintWriter(err))).isZero();
        assertThat(Files.readString(outDir.resolve("Dockerfile"), StandardCharsets.UTF_8))
                .contains("extract --layers")
                .contains("EXPOSE 8085 9090")
                .contains("http://127.0.0.1:${MANAGEMENT_PORT:-9090}/actuator/health/readiness");

        assertThat(ChaosCli.execute(new String[]{
                "generate", "k8s", "--name", "invoice-service", "--port", "8085", "--output", outDir.toString()
        }, new PrintWriter(out), new PrintWriter(err))).isZero();
        Path k8sManifestPath = outDir.resolve("k8s/invoice-service-deployment.yaml");
        assertThat(k8sManifestPath).exists();
        String k8sYaml = Files.readString(k8sManifestPath, StandardCharsets.UTF_8);
        assertThat(k8sYaml)
                .contains("automountServiceAccountToken: false")
                .contains("fsGroup: 10001")
                .contains("type: RuntimeDefault")
                .contains("allowPrivilegeEscalation: false")
                .contains("readOnlyRootFilesystem: true")
                .contains("drop: [\"ALL\"]")
                .contains("mountPath: /tmp")
                .contains("mountPath: /app/logs")
                .contains("name: management")
                .contains("containerPort: 9090")
                .contains("prometheus.io/port: \"9090\"")
                .contains("port: management")
                .contains("name: invoice-service-secrets")
                .contains("CHAOS_AUTHORIZATION_JWK_REDIS_ENCRYPTION_KEY");
    }

    @Test
    void createShouldRejectNamesAndPackagesThatEscapeOutputOrBreakSource() throws Exception {
        Path output = Files.createDirectories(tempDir.resolve("out"));
        List<String[]> invalid = List.of(
                new String[]{"create", "project", "../escape", "--output", output.toString()},
                new String[]{"create", "service", "a/b", "--output", output.toString()},
                new String[]{"create", "module", "Upper", "--output", output.toString()},
                new String[]{"create", "project", "demo", "--package", "com.acme/../x", "--output", output.toString()},
                new String[]{"create", "project", "demo", "--package", "com.class", "--output", output.toString()},
                new String[]{"create", "project", "demo", "--group-id", "com.acme\n<x>", "--output", output.toString()},
                new String[]{"create", "project", "9demo", "--output", output.toString()});
        for (String[] args : invalid) {
            StringWriter err = new StringWriter();
            assertThat(ChaosCli.execute(args, new PrintWriter(new StringWriter()), new PrintWriter(err)))
                    .as(String.join(" ", args)).isEqualTo(1);
            assertThat(err.toString()).as(String.join(" ", args)).contains("执行失败");
        }
        assertThat(tempDir.resolve("escape")).doesNotExist();
        try (var entries = Files.list(output)) {
            assertThat(entries).isEmpty();
        }
    }

    @Test
    void generateManifestsShouldRejectYamlInjectionAndPathTraversal() throws Exception {
        Path output = tempDir.resolve("manifests");
        List<String[]> invalid = List.of(
                new String[]{"generate", "k8s", "--name", "../../evil", "--output", output.toString()},
                new String[]{"generate", "k8s", "--name", "app\n  hostNetwork: true", "--output", output.toString()},
                new String[]{"generate", "k8s", "--name", "app", "--namespace", "kube-system\nx: y",
                        "--output", output.toString()},
                new String[]{"generate", "k8s", "--name", "app", "--image", "nginx:1\n          privileged: true",
                        "--output", output.toString()},
                new String[]{"generate", "k8s", "--name", "app", "--image", "\"nginx\"", "--output", output.toString()},
                new String[]{"generate", "docker", "--name", "app\nRUN rm -rf /", "--output", output.toString()});
        for (String[] args : invalid) {
            StringWriter err = new StringWriter();
            assertThat(ChaosCli.execute(args, new PrintWriter(new StringWriter()), new PrintWriter(err)))
                    .as(String.join(" ", args)).isEqualTo(1);
            assertThat(err.toString()).contains("不合法");
        }
        assertThat(output).doesNotExist();

        StringWriter out = new StringWriter();
        assertThat(ChaosCli.execute(new String[]{
                "generate", "k8s", "--name", "order-service", "--namespace", "shop",
                "--image", "registry.example.com:5000/shop/order-service:1.2.3", "--output", output.toString()
        }, new PrintWriter(out), new PrintWriter(new StringWriter()))).isZero();
        assertThat(Files.readString(output.resolve("k8s/order-service-deployment.yaml"), StandardCharsets.UTF_8))
                .contains("image: registry.example.com:5000/shop/order-service:1.2.3")
                .contains("namespace: shop");
    }

    @Test
    void generateShouldValidatePackageAndDefaultAuthorToSystemUser() throws Exception {
        Path ddl = tempDir.resolve("schema.sql");
        Files.writeString(ddl, "CREATE TABLE t_invoice (id BIGINT PRIMARY KEY COMMENT '主键') COMMENT='发票';",
                StandardCharsets.UTF_8);
        Path outDir = tempDir.resolve("gen");
        StringWriter err = new StringWriter();
        assertThat(ChaosCli.execute(new String[]{
                "generate", "entity", "--sql", ddl.toString(), "--package", "com.acme/../evil", "--output", outDir.toString()
        }, new PrintWriter(new StringWriter()), new PrintWriter(err))).isEqualTo(1);
        assertThat(err.toString()).contains("--package");
        assertThat(outDir).doesNotExist();

        assertThat(ChaosCli.execute(new String[]{
                "generate", "entity", "--sql", ddl.toString(), "--package", "com.acme.invoice", "--output", outDir.toString()
        }, new PrintWriter(new StringWriter()), new PrintWriter(new StringWriter()))).isZero();
        assertThat(Files.readString(outDir.resolve("src/main/java/com/acme/invoice/domain/model/invoice/Invoice.java"),
                StandardCharsets.UTF_8)).doesNotContain("@author Michael");
    }
}
