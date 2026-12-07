package com.chaos.codegen;

import java.util.List;

/**
 * 代码生成器的汇总执行结果。
 *
 * @param dryRun 是否为不落盘的预览模式
 * @param artifacts 全部生成或跳过的文件明细列表
 * @author Michael
 * @since 1.0.0
 */
public record GenerationResult(
        boolean dryRun,
        List<GeneratedArtifact> artifacts
) {

    public GenerationResult {
        artifacts = artifacts == null ? List.of() : List.copyOf(artifacts);
    }

    /**
     * 汇总全部发生变更文件的 Unified Diff 预览文本。
     *
     * @return 完整 Diff 字符串
     */
    public String combinedDiff() {
        StringBuilder sb = new StringBuilder();
        for (GeneratedArtifact artifact : artifacts) {
            if (artifact.diff() != null && !artifact.diff().isEmpty()) {
                sb.append(artifact.diff());
            }
        }
        return sb.toString();
    }
}
