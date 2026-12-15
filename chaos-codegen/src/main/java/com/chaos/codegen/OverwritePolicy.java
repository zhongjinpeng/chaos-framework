package com.chaos.codegen;

/**
 * 目标文件已存在时的写入保护策略。
 *
 * @author Michael
 * @since 1.0.0
 */
public enum OverwritePolicy {
    /**
     * 保留手工扩展保护区（{@code // @chaos-preserve-start:id} ... {@code // @chaos-preserve-end:id}）并刷新其余模板代码。
     */
    PRESERVE_REGIONS,
    /**
     * 跳过已存在的文件，绝不覆盖手工修改。
     */
    SKIP_EXISTING,
    /**
     * 强制全量覆盖。
     */
    OVERWRITE
}
