package com.chaos.cli;

import com.chaos.codegen.ArchitectureStyle;
import com.chaos.codegen.ArtifactKind;
import com.chaos.codegen.CodeGenerator;
import com.chaos.codegen.GeneratedArtifact;
import com.chaos.codegen.GenerationRequest;
import com.chaos.codegen.GenerationResult;
import com.chaos.codegen.OverwritePolicy;
import com.chaos.codegen.naming.DefaultNamingStrategy;
import com.chaos.codegen.schema.JdbcSchemaInspector;
import com.chaos.codegen.schema.SqlDdlSchemaParser;
import com.chaos.codegen.schema.TableModel;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Chaos Framework 开发者平台统一命令行工具（支持 {@code chaos} 与 {@code framework} 命令别名）。
 *
 * <p>核心子命令矩阵：</p>
 * <ul>
 *     <li>{@code chaos create project|service|module <name> [--template ddd|layered|gateway|auth-server|monolith|microservice|api-service|reactive-service|job-worker|mq-consumer|multi-tenant]}</li>
 *     <li>{@code chaos generate entity|dto|vo|mapper|service|controller|crud|api --sql <ddl.sql> | --jdbc-url <url> [--style ddd|layered] [--dry-run] [--diff]}</li>
 *     <li>{@code chaos generate docker|k8s --name <service-name> [--output <dir>]}</li>
 *     <li>{@code chaos doctor [--dir <project-dir>]}</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ChaosCli {

    private ChaosCli() {
    }

    /**
     * CLI 进程主入口。
     *
     * @param args 命令行参数数组
     */
    public static void main(String[] args) {
        PrintWriter out = new PrintWriter(System.console() != null ? System.console().writer()
                : new java.io.OutputStreamWriter(java.io.FileDescriptor.out != null
                        ? new java.io.FileOutputStream(java.io.FileDescriptor.out)
                        : java.io.OutputStream.nullOutputStream(), StandardCharsets.UTF_8), true);
        PrintWriter err = new PrintWriter(new java.io.OutputStreamWriter(
                new java.io.FileOutputStream(java.io.FileDescriptor.err), StandardCharsets.UTF_8), true);
        int code = execute(args, out, err);
        if (code != 0) {
            System.exit(code);
        }
    }

    /**
     * 可编程测试的 CLI 执行入口（不触发 {@code System.exit}，所有输出定向到传入的 Writer）。
     *
     * @param args 命令行参数
     * @param out 标准输出流
     * @param err 标准错误流
     * @return 退出状态码（{@code 0} 表示成功）
     */
    public static int execute(String[] args, PrintWriter out, PrintWriter err) {
        if (args == null || args.length == 0 || isHelp(args[0])) {
            printUsage(out);
            return 0;
        }
        String command = args[0].toLowerCase(Locale.ROOT);
        try {
            return switch (command) {
                case "version", "--version", "-v" -> {
                    out.println("Chaos Framework CLI " + ChaosCliVersion.frameworkVersion() + " (Java " + Runtime.version() + ")");
                    yield 0;
                }
                case "create" -> handleCreate(Arrays.copyOfRange(args, 1, args.length), out);
                case "generate", "gen" -> handleGenerate(Arrays.copyOfRange(args, 1, args.length), out);
                case "doctor" -> handleDoctor(Arrays.copyOfRange(args, 1, args.length), out, err);
                default -> {
                    err.println("未知子命令: " + args[0]);
                    printUsage(out);
                    yield 2;
                }
            };
        } catch (RuntimeException | IOException ex) {
            err.println("执行失败: " + ex.getMessage());
            return 1;
        }
    }

    private static int handleCreate(String[] args, PrintWriter out) {
        if (args.length < 2 || Arrays.stream(args).anyMatch(ChaosCli::isHelp)) {
            out.println("用法: chaos create <project|service|module> <name> [--template <type>] [--group-id <gid>] [--package <pkg>] [--output <dir>] [--dry-run]");
            return args.length == 0 ? 2 : 0;
        }
        String kind = args[0].toLowerCase(Locale.ROOT);
        if (!Set.of("project", "service", "module").contains(kind)) {
            throw new IllegalArgumentException("create 目标仅支持 project / service / module，当前输入: " + kind);
        }
        String name = args[1];
        if (name.startsWith("-")) {
            // 防止把选项当成名称，在当前目录创建以 "-" 开头的工程
            throw new IllegalArgumentException("缺少名称：create " + kind + " 的第二个参数应为名称，当前输入: " + name);
        }
        // 名称会作为目录名、artifactId 与镜像名使用，限定为 DNS-1123 label 防止 ../ 等写出输出目录
        CliInputValidator.requireDnsLabel(name, kind + " 名称");
        Map<String, String> opts = parseOptions(Arrays.copyOfRange(args, 2, args.length));
        String groupId = CliInputValidator.requireGroupId(opts.getOrDefault("group-id", "com.example"));
        String basePackage = opts.containsKey("package")
                ? CliInputValidator.requireJavaPackage(opts.get("package"), "--package")
                : CliInputValidator.requireJavaPackage(
                        groupId + "." + name.replaceAll("[^A-Za-z0-9]", "").toLowerCase(Locale.ROOT),
                        "由 --group-id 与名称推导的默认包名（可用 --package 显式指定）");
        ProjectTemplateType template = ProjectTemplateType.fromCli(opts.getOrDefault("template", "ddd"));
        Path outputRoot = Path.of(opts.getOrDefault("output", "."));
        boolean dryRun = opts.containsKey("dry-run");

        List<String> files = ProjectScaffolder.scaffold(kind, name, groupId, basePackage, template, outputRoot, dryRun);
        out.println((dryRun ? "[DRY-RUN] 预览创建 " : "已成功创建 ") + kind + " '" + name
                + "'（模板: " + template.cliName() + "，共 " + files.size() + " 个文件）：");
        for (String f : files) {
            out.println("  + " + f);
        }
        return 0;
    }

    private static int handleGenerate(String[] args, PrintWriter out) throws IOException {
        if (args.length < 1 || Arrays.stream(args).anyMatch(ChaosCli::isHelp)) {
            out.println("用法: chaos generate <entity|dto|vo|mapper|service|controller|crud|api|test|docker|k8s> [选项]");
            return args.length == 0 ? 2 : 0;
        }
        String target = args[0].toLowerCase(Locale.ROOT);
        Map<String, String> opts = parseOptions(Arrays.copyOfRange(args, 1, args.length));
        boolean dryRun = opts.containsKey("dry-run");
        Path outputDir = Path.of(opts.getOrDefault("output", "."));

        if ("docker".equals(target)) {
            String appName = CliInputValidator.requireDnsLabel(opts.getOrDefault("name", "chaos-app"), "--name");
            int port = Integer.parseInt(opts.getOrDefault("port", "8080"));
            int managementPort = Integer.parseInt(opts.getOrDefault(
                    "management-port", String.valueOf(CloudNativeManifestGenerator.DEFAULT_MANAGEMENT_PORT)));
            String dockerfile = CloudNativeManifestGenerator.renderDockerfile(appName, port, managementPort);
            if (!dryRun) {
                Files.createDirectories(outputDir);
                Files.writeString(outputDir.resolve("Dockerfile"), dockerfile, StandardCharsets.UTF_8);
            }
            out.println((dryRun ? "[DRY-RUN] " : "") + "已生成 Dockerfile (" + appName + ":" + port + ")");
            if (dryRun || opts.containsKey("diff")) {
                out.println(dockerfile);
            }
            return 0;
        }

        if ("k8s".equals(target)) {
            String appName = CliInputValidator.requireDnsLabel(opts.getOrDefault("name", "chaos-app"), "--name");
            String namespace = CliInputValidator.requireDnsLabel(
                    opts.getOrDefault("namespace", "chaos-system"), "--namespace");
            String image = CliInputValidator.requireImageReference(
                    opts.getOrDefault("image", "registry.example.com/chaos/" + appName + ":1.0.0"));
            int port = Integer.parseInt(opts.getOrDefault("port", "8080"));
            int managementPort = Integer.parseInt(opts.getOrDefault(
                    "management-port", String.valueOf(CloudNativeManifestGenerator.DEFAULT_MANAGEMENT_PORT)));
            String manifest = CloudNativeManifestGenerator.renderKubernetesManifest(
                    appName, namespace, image, port, managementPort);
            if (!dryRun) {
                Path manifestFile = CliInputValidator.resolveWithin(outputDir, "k8s/" + appName + "-deployment.yaml");
                Files.createDirectories(manifestFile.getParent());
                Files.writeString(manifestFile, manifest, StandardCharsets.UTF_8);
            }
            out.println((dryRun ? "[DRY-RUN] " : "") + "已生成 Kubernetes 清单 k8s/" + appName + "-deployment.yaml");
            if (dryRun || opts.containsKey("diff")) {
                out.println(manifest);
            }
            return 0;
        }

        Set<ArtifactKind> kinds = resolveArtifactKinds(target);
        List<String> prefixes = opts.containsKey("strip-prefix")
                ? Arrays.stream(opts.get("strip-prefix").split(",")).map(String::trim).toList()
                : List.of("t_", "biz_", "sys_");
        DefaultNamingStrategy naming = new DefaultNamingStrategy(prefixes);
        List<TableModel> tables = loadTables(opts, naming);
        if (tables.isEmpty()) {
            throw new IllegalArgumentException("未找到任何待生成的数据库表（请检查 --sql 或 --jdbc-url / --tables 参数）");
        }
        ArchitectureStyle style = "layered".equalsIgnoreCase(opts.getOrDefault("style", "ddd"))
                ? ArchitectureStyle.LAYERED
                : ArchitectureStyle.DDD;
        OverwritePolicy overwrite = switch (opts.getOrDefault("overwrite", "preserve").toLowerCase(Locale.ROOT)) {
            case "skip" -> OverwritePolicy.SKIP_EXISTING;
            case "force", "overwrite" -> OverwritePolicy.OVERWRITE;
            default -> OverwritePolicy.PRESERVE_REGIONS;
        };
        Path customTpl = opts.containsKey("template-dir") ? Path.of(opts.get("template-dir")) : null;
        String basePackage = CliInputValidator.requireJavaPackage(
                opts.getOrDefault("package", "com.example.module"), "--package");
        // 未指定时由 GenerationRequest 取当前系统用户名
        String author = opts.get("author");

        GenerationResult result = new CodeGenerator().generate(new GenerationRequest(
                outputDir, basePackage, author, style, kinds, overwrite, dryRun, customTpl, naming, tables,
                opts.get("service-name")));
        long conflicts = 0;
        for (GeneratedArtifact artifact : result.artifacts()) {
            out.println("  [" + artifact.action() + "] " + artifact.relativePath());
            if (artifact.action() == GeneratedArtifact.Action.CONFLICT) {
                conflicts++;
            }
        }
        if (conflicts > 0) {
            out.println("  " + conflicts + " 个已有文件含保护区之外的手工修改或非生成器创建，未覆盖；"
                    + "确认替换请加 --overwrite force，先用 --diff 查看差异");
        }
        if (opts.containsKey("diff") || dryRun) {
            String diff = result.combinedDiff();
            if (!diff.isEmpty()) {
                out.println(diff);
            }
        }
        return 0;
    }

    private static int handleDoctor(String[] args, PrintWriter out, PrintWriter err) throws IOException {
        Map<String, String> opts = parseOptions(args);
        Path dir = Path.of(opts.getOrDefault("dir", "."));
        List<String> issues = ProjectDoctor.inspect(dir);
        if (opts.containsKey("write-baseline")) {
            Path baseline = Path.of(opts.get("write-baseline"));
            DoctorBaseline.write(issues, baseline);
            out.println("已把 " + issues.size() + " 项存量问题写入 " + baseline);
            return 0;
        }
        if (opts.containsKey("baseline")) {
            Path baseline = Path.of(opts.get("baseline"));
            int fixed = DoctorBaseline.countFixed(issues, baseline);
            if (fixed > 0) {
                out.println("清单中有 " + fixed + " 项已经修复，请用 --write-baseline 更新 " + baseline);
            }
            issues = DoctorBaseline.filterNew(issues, baseline);
        }
        if (issues.isEmpty()) {
            out.println("Chaos Doctor 检查通过：未发现工程结构或生产安全隐患 (" + dir + ")");
            return 0;
        }
        err.println("Chaos Doctor 发现 " + issues.size() + " 项问题：");
        for (String issue : issues) {
            err.println("  - " + issue);
        }
        return 1;
    }

    private static List<TableModel> loadTables(Map<String, String> opts, DefaultNamingStrategy naming)
            throws IOException {
        Set<String> tableFilter = new LinkedHashSet<>();
        if (opts.containsKey("tables")) {
            Arrays.stream(opts.get("tables").split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .forEach(tableFilter::add);
        }
        if (opts.containsKey("sql")) {
            String ddl = Files.readString(Path.of(opts.get("sql")), StandardCharsets.UTF_8);
            List<TableModel> parsed = new SqlDdlSchemaParser(naming).parse(ddl);
            if (tableFilter.isEmpty()) {
                return parsed;
            }
            return parsed.stream()
                    .filter(t -> tableFilter.stream().anyMatch(f -> f.equalsIgnoreCase(t.tableName())))
                    .toList();
        }
        if (opts.containsKey("jdbc-url")) {
            try (Connection conn = DriverManager.getConnection(
                    opts.get("jdbc-url"),
                    opts.getOrDefault("user", ""),
                    opts.getOrDefault("password", ""))) {
                return new JdbcSchemaInspector(naming).inspectTables(conn, tableFilter);
            } catch (java.sql.SQLException ex) {
                throw new IllegalStateException("JDBC 元数据读取失败: " + ex.getMessage(), ex);
            }
        }
        throw new IllegalArgumentException("请通过 --sql <schema.sql> 或 --jdbc-url <jdbc:... > 指定表结构来源");
    }

    private static Set<ArtifactKind> resolveArtifactKinds(String target) {
        return switch (target) {
            case "entity" -> Set.of(ArtifactKind.ENTITY);
            case "dto" -> Set.of(ArtifactKind.DTO);
            case "vo" -> Set.of(ArtifactKind.VO);
            case "mapper" -> Set.of(ArtifactKind.MAPPER);
            case "service" -> Set.of(ArtifactKind.SERVICE);
            case "controller" -> Set.of(ArtifactKind.CONTROLLER);
            case "api" -> Set.of(ArtifactKind.API);
            case "test" -> Set.of(ArtifactKind.TEST);
            case "crud", "all" -> Set.of(ArtifactKind.ALL);
            default -> throw new IllegalArgumentException("不支持的生成目标: " + target);
        };
    }

    private static Map<String, String> parseOptions(String[] args) {
        Map<String, String> opts = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            String token = args[i];
            if (token.startsWith("--")) {
                String raw = token.substring(2);
                int eq = raw.indexOf('=');
                if (eq > 0) {
                    opts.put(raw.substring(0, eq), raw.substring(eq + 1));
                } else if (i + 1 < args.length && !args[i + 1].startsWith("--")) {
                    opts.put(raw, args[++i]);
                } else {
                    opts.put(raw, "true");
                }
            }
        }
        return opts;
    }

    private static boolean isHelp(String arg) {
        return "help".equalsIgnoreCase(arg) || "--help".equalsIgnoreCase(arg) || "-h".equalsIgnoreCase(arg);
    }

    private static void printUsage(PrintWriter out) {
        out.println("""
                Chaos Framework CLI (命令别名: chaos / framework)
                用法:
                  chaos create <project|service|module> <name> [--template <type>] [--group-id <gid>] [--package <pkg>] [--output <dir>] [--dry-run]
                  chaos generate <entity|dto|vo|mapper|service|controller|test|crud|api> (--sql <file> | --jdbc-url <url> [--user <u>] [--password <p>])
                         [--tables <t1,t2>] [--strip-prefix <p1,p2>] [--style ddd|layered] [--package <pkg>] [--author <name，默认系统用户名>]
                         [--overwrite preserve|skip|force] [--template-dir <dir>] [--output <dir>] [--dry-run] [--diff]
                         [--service-name <name>]  api 契约中 @FeignClient 的服务名，默认取包名最后一段加 -service
                  chaos generate <docker|k8s> --name <service-name> [--port <port>] [--management-port <port>] [--namespace <ns>] [--image <img:tag>] [--output <dir>] [--dry-run]
                  chaos doctor [--dir <project-dir>] [--baseline <file> | --write-baseline <file>]
                         --write-baseline 把现有问题写入清单；--baseline 只报告清单之外新增的问题

                内置工程模板 (--template，默认 ddd):
                  monolith | microservice | gateway | auth-server | api-service | reactive-service | job-worker | mq-consumer | ddd | layered | multi-tenant

                --overwrite（默认 preserve）：已有文件含保护区之外的手工修改或非生成器创建时输出 [CONFLICT] 且不写入；
                  skip 跳过所有已存在文件；force 整体覆盖。
                """);
    }
}
