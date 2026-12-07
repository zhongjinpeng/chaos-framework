package com.chaos.cli;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 设计文档模板，供 {@code chaos create project} 写入新工程的 {@code docs/} 目录。
 *
 * <p>模板唯一来源是框架文档 {@code chaos-docs/.../standards/templates}，构建时由 Maven 资源配置原样打入本模块，
 * 不在 CLI 中维护副本，保证生成工程拿到的模板与《设计文档规范》一致。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class DesignDocTemplates {

    /**
     * 全部设计文档模板名（不含扩展名），与 {@code docs/design} 下的文件名一致。
     */
    public static final List<String> DESIGN_DOCS =
            List.of("service-design", "domain-model", "api-design", "database-design", "event-design");

    private static final String RESOURCE_DIR = "design-templates/";

    private DesignDocTemplates() {
    }

    /**
     * 读取指定模板内容。
     *
     * @param name 模板名，如 {@code service-design}、{@code adr}
     * @return 模板 Markdown 文本
     * @throws IllegalStateException 模板未打入 CLI（未经 Maven 构建）时抛出
     */
    public static String load(String name) {
        String resource = RESOURCE_DIR + name + ".md";
        try (InputStream in = DesignDocTemplates.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("设计文档模板缺失: " + resource + "，请通过 Maven 构建 chaos-cli");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException("读取设计文档模板失败: " + resource, ex);
        }
    }
}
