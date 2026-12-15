package com.chaos.cli;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Properties;

/**
 * CLI 所属的框架版本。
 *
 * <p>版本号在构建时通过 Maven 资源过滤写入 {@code chaos-cli.properties}，与 {@code .mvn/maven.config} 的
 * {@code revision} 保持一致。生成的工程以该版本引用 {@code chaos-boot-parent}，保证“哪个版本的 CLI
 * 生成哪个版本的工程”，框架升级后无需修改 CLI 源码。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ChaosCliVersion {

    private static final String RESOURCE = "chaos-cli.properties";

    private static final String VERSION = load();

    private ChaosCliVersion() {
    }

    /**
     * 返回 CLI 所属的框架版本。
     *
     * @return 框架版本号，例如 {@code 1.0.0}
     */
    public static String frameworkVersion() {
        return VERSION;
    }

    private static String load() {
        try (InputStream in = ChaosCliVersion.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("CLI 版本资源缺失: " + RESOURCE + "，请通过 Maven 构建 chaos-cli");
            }
            Properties properties = new Properties();
            properties.load(in);
            String version = properties.getProperty("framework.version", "").trim();
            // 未经资源过滤（例如 IDE 直接运行未处理的资源）时占位符原样保留，必须显式失败而不是生成错误版本的工程
            if (version.isEmpty() || version.startsWith("${")) {
                throw new IllegalStateException("CLI 版本资源未经 Maven 过滤: framework.version=" + version);
            }
            return version;
        } catch (IOException ex) {
            throw new UncheckedIOException("读取 CLI 版本资源失败: " + RESOURCE, ex);
        }
    }
}
