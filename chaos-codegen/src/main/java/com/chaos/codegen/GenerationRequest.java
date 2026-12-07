package com.chaos.codegen;

import com.chaos.codegen.naming.DefaultNamingStrategy;
import com.chaos.codegen.naming.NamingStrategy;
import com.chaos.codegen.schema.TableModel;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 代码生成执行请求配置。
 *
 * @param outputDir 输出工程根目录（{@code src/main/java} 的父目录）
 * @param basePackage 业务基础包名（如 {@code com.acme.order}）
 * @param author JavaDoc {@code @author} 署名，默认 {@code Michael}
 * @param style 架构风格（{@link ArchitectureStyle#DDD} 或 {@link ArchitectureStyle#LAYERED}）
 * @param artifactKinds 需要生成的产物种类集合（包含 {@link ArtifactKind#ALL} 时生成全套）
 * @param overwritePolicy 已存在文件的保护策略
 * @param dryRun 为 {@code true} 时仅在内存计算产物与 Diff 预览，不写入磁盘
 * @param customTemplateDir 可选外部自定义模板覆盖目录（可为 {@code null}）
 * @param namingStrategy 表名/字段名映射策略
 * @param tables 待生成的表模型列表（支持单表或多表批量生成）
 * @param serviceName 提供方服务名（{@code spring.application.name}），用于 API 契约的 {@code @FeignClient(name)}；
 *                    为空时取基础包名最后一段加 {@code -service}
 * @author Michael
 * @since 1.0.0
 */
public record GenerationRequest(
        Path outputDir,
        String basePackage,
        String author,
        ArchitectureStyle style,
        Set<ArtifactKind> artifactKinds,
        OverwritePolicy overwritePolicy,
        boolean dryRun,
        Path customTemplateDir,
        NamingStrategy namingStrategy,
        List<TableModel> tables,
        String serviceName
) {

    public GenerationRequest {
        Objects.requireNonNull(outputDir, "outputDir must not be null");
        if (basePackage == null || basePackage.isBlank()) {
            throw new IllegalArgumentException("basePackage must not be blank");
        }
        basePackage = basePackage.strip();
        author = author == null || author.isBlank() ? "Michael" : author.strip();
        style = style == null ? ArchitectureStyle.DDD : style;
        artifactKinds = artifactKinds == null || artifactKinds.isEmpty()
                ? Set.of(ArtifactKind.ALL)
                : Set.copyOf(artifactKinds);
        overwritePolicy = overwritePolicy == null ? OverwritePolicy.PRESERVE_REGIONS : overwritePolicy;
        namingStrategy = namingStrategy == null ? new DefaultNamingStrategy() : namingStrategy;
        tables = tables == null ? List.of() : List.copyOf(tables);
        serviceName = serviceName == null || serviceName.isBlank()
                ? basePackage.substring(basePackage.lastIndexOf('.') + 1) + "-service"
                : serviceName.strip();
    }

    /**
     * 判断本次请求是否要求生成指定类型的代码产物。
     *
     * @param kind 产物类型
     * @return 需要生成时返回 {@code true}
     */
    public boolean includes(ArtifactKind kind) {
        return artifactKinds.contains(ArtifactKind.ALL) || artifactKinds.contains(kind);
    }
}
