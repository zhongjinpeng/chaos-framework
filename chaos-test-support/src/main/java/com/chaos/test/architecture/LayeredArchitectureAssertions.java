package com.chaos.test.architecture;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 传统四层架构（{@code LAYERED}：{@code controller -> service -> mapper -> entity}）源码结构与跨子模块边界断言。
 *
 * <p>与 {@link DddArchitectureAssertions} 对称提供给采用传统分层 CRUD 架构的业务项目，强制守护：</p>
 * <ul>
 *     <li>Controller 严禁跳过 Service 直连 Mapper，严禁直接返回或接收数据库 Entity；</li>
 *     <li>边界传输与视图对象统一使用全大写 {@code *DTO} / {@code *VO}，杜绝 {@code *Dto} / {@code *Vo} 混写；</li>
 *     <li>同一服务内跨业务子模块调用仅允许引用对方公开的 {@code service} 接口与 {@code model.*}（DTO/VO/Event），
 *     严禁穿透引用兄弟模块的 {@code service.impl}、{@code mapper}、{@code entity} 或 {@code controller}。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class LayeredArchitectureAssertions {

    private static final Pattern IMPORT_STATEMENT =
            Pattern.compile("\\bimport\\s+(?:static\\s+)?([A-Za-z0-9_.*]+)\\s*;");

    private LayeredArchitectureAssertions() {
    }

    /**
     * 校验单个业务模块或子模块的传统四层目录结构、类型命名后缀与层间依赖禁令。
     *
     * @param javaSourceRoot Maven 主源码目录（如 {@code Path.of("src/main/java")}）
     * @param basePackage 模块根包（如 {@code com.chaos.examples.crm.ticket}）
     */
    public static void assertFourTierStructure(Path javaSourceRoot, String basePackage) {
        Path root = javaSourceRoot.resolve(basePackage.replace('.', '/'));
        List<String> violations = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            violations.add("模块根包目录不存在: " + root);
        } else {
            inspectControllers(root.resolve("controller"), violations);
            inspectServices(root.resolve("service"), violations);
            inspectDirectSuffix(root.resolve("mapper"), "Mapper", violations);
            inspectDirectSuffix(root.resolve("entity"), "Entity", violations);
            inspectDirectSuffix(root.resolve("model/dto"), "DTO", violations);
            inspectDirectSuffix(root.resolve("model/vo"), "VO", violations);
            inspectDirectSuffix(root.resolve("model/event"), "Event", violations);
            inspectDirectSuffix(root.resolve("listener"), "Listener", violations);
        }
        assertTrue(violations.isEmpty(), () -> "LAYERED 四层架构约束不满足:\n" + String.join("\n", violations));
    }

    /**
     * 校验同一微服务内调用方子模块对兄弟子模块的跨模块 import 边界。
     *
     * <p>调用方仅允许依赖兄弟模块的 {@code <sibling>.service.<Interface>}（不含 {@code service.impl}）
     * 以及 {@code <sibling>.model.*}（{@code dto} / {@code vo} / {@code event}）。</p>
     *
     * @param callerSourceRoot 调用方子模块的 {@code src/main/java}
     * @param siblingBasePackages 被依赖兄弟子模块的根包列表
     */
    public static void assertSiblingModuleBoundaries(Path callerSourceRoot, List<String> siblingBasePackages) {
        List<String> violations = new ArrayList<>();
        for (Path file : javaFiles(callerSourceRoot, violations)) {
            String source = read(file, violations);
            Matcher matcher = IMPORT_STATEMENT.matcher(source);
            while (matcher.find()) {
                String imported = matcher.group(1);
                for (String siblingPkg : siblingBasePackages) {
                    String prefix = siblingPkg + ".";
                    if (!imported.startsWith(prefix)) {
                        continue;
                    }
                    String relative = imported.substring(prefix.length());
                    boolean allowedServiceInterface = relative.startsWith("service.")
                            && !relative.startsWith("service.impl.");
                    boolean allowedPublicModel = relative.startsWith("model.");
                    if (!allowedServiceInterface && !allowedPublicModel) {
                        violations.add(file + " 跨业务子模块非法穿透依赖兄弟内部实现: " + imported);
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(), () -> "LAYERED 跨子模块边界约束不满足:\n" + String.join("\n", violations));
    }

    private static void inspectControllers(Path controllerDir, List<String> violations) {
        for (Path file : javaFiles(controllerDir, violations)) {
            String name = typeName(file);
            if (!name.endsWith("Controller")) {
                violations.add(file + " controller 包下类型必须以 Controller 结尾");
            }
            String source = read(file, violations);
            Matcher matcher = IMPORT_STATEMENT.matcher(source);
            while (matcher.find()) {
                String imported = matcher.group(1);
                if (imported.contains(".entity.") || imported.contains(".mapper.")) {
                    violations.add(file + " Controller 禁止直接依赖 Entity 或 Mapper: " + imported);
                }
            }
        }
    }

    private static void inspectServices(Path serviceDir, List<String> violations) {
        if (!Files.isDirectory(serviceDir)) {
            return;
        }
        for (Path file : javaFiles(serviceDir, violations)) {
            String normalized = file.toString().replace('\\', '/');
            String name = typeName(file);
            if (normalized.contains("/service/impl/")) {
                if (!name.endsWith("ServiceImpl")) {
                    violations.add(file + " service.impl 包下类型必须以 ServiceImpl 结尾");
                }
            } else if (!name.endsWith("Service")) {
                violations.add(file + " service 包下接口必须以 Service 结尾");
            }
        }
    }

    private static void inspectDirectSuffix(Path dir, String expectedSuffix, List<String> violations) {
        for (Path file : javaFiles(dir, violations)) {
            if (!typeName(file).endsWith(expectedSuffix)) {
                violations.add(file + " 必须严格以 " + expectedSuffix + " 结尾");
            }
        }
    }

    private static List<Path> javaFiles(Path directory, List<String> violations) {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> paths = Files.walk(directory)) {
            return paths.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".java"))
                    .sorted()
                    .toList();
        } catch (IOException ex) {
            violations.add("无法扫描目录 " + directory + ": " + ex.getMessage());
            return List.of();
        }
    }

    private static String read(Path file, List<String> violations) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            violations.add("无法读取文件 " + file + ": " + ex.getMessage());
            return "";
        }
    }

    private static String typeName(Path file) {
        String fileName = file.getFileName().toString();
        return fileName.substring(0, fileName.length() - ".java".length());
    }
}
