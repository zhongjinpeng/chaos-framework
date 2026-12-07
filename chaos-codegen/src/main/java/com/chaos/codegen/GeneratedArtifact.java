package com.chaos.codegen;

/**
 * 单个生成文件的产出快照（含动作类型与相对现有文件的 Unified Diff）。
 *
 * @param relativePath 相对模块根目录的目标文件路径
 * @param content 最终合并后的文件内容
 * @param action 执行动作（{@code CREATE} / {@code UPDATE} / {@code SKIP} / {@code CONFLICT}）
 * @param diff 相对现有磁盘文件的 Unified Diff 文本（无差异或跳过时为空串；{@code CONFLICT} 时为若强制覆盖将产生的差异）
 * @author Michael
 * @since 1.0.0
 */
public record GeneratedArtifact(
        String relativePath,
        String content,
        Action action,
        String diff
) {
    /**
     * 文件生成动作类型。
     */
    public enum Action {
        /**
         * 目标文件不存在，新建文件。
         */
        CREATE,
        /**
         * 目标文件已存在，按覆盖策略更新内容。
         */
        UPDATE,
        /**
         * 内容无变化，或 {@code SKIP_EXISTING} 策略下文件已存在，未写入。
         */
        SKIP,
        /**
         * {@code PRESERVE_REGIONS} 策略下目标文件含保护区之外的手工修改，或不是生成器创建的，拒绝覆盖。
         *
         * <p>保护区合并只能保留标记内的代码，此时合并会丢失手工代码；判定依据见
         * {@link com.chaos.codegen.merge.GenerationManifest}。确认要替换时使用 {@code OVERWRITE} 策略
         * （CLI：{@code --overwrite force}），{@link GeneratedArtifact#diff()} 给出强制覆盖将产生的差异。</p>
         */
        CONFLICT
    }
}
