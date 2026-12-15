package com.chaos.cli;

import com.chaos.codegen.naming.JavaNames;
import java.nio.file.Path;
import java.util.regex.Pattern;

/**
 * 命令行输入校验：名称、包名、镜像等会被拼进文件路径、POM 与 YAML，必须先限定字符集，
 * 并保证最终写入路径不越出输出目录。
 *
 * @author Michael
 * @since 1.0.0
 */
final class CliInputValidator {

    /**
     * Kubernetes DNS-1123 label：小写字母数字与中划线，首尾为字母数字，最长 63 个字符。
     */
    private static final Pattern DNS_LABEL = Pattern.compile("[a-z0-9]([-a-z0-9]{0,61}[a-z0-9])?");

    private static final Pattern GROUP_ID = Pattern.compile("[A-Za-z0-9_-]+(\\.[A-Za-z0-9_-]+)*");

    /**
     * 容器镜像引用：{@code [registry[:port]/]path[:tag][@sha256:digest]}，不允许空白、引号等 YAML 特殊字符。
     */
    private static final Pattern IMAGE_REFERENCE = Pattern.compile(
            "[a-z0-9]+(?:[._-]+[a-z0-9]+)*(?::[0-9]{1,5})?"
                    + "(?:/[a-z0-9]+(?:[._-]+[a-z0-9]+)*)*"
                    + "(?::[A-Za-z0-9_][A-Za-z0-9_.-]{0,127})?"
                    + "(?:@sha256:[a-f0-9]{64})?");

    private CliInputValidator() {
    }

    /**
     * 校验工程/服务/模块名或 Kubernetes 资源名为 DNS-1123 label。
     *
     * @param value 输入值
     * @param label 参数说明（用于错误提示）
     * @return 原值
     */
    static String requireDnsLabel(String value, String label) {
        if (value == null || !DNS_LABEL.matcher(value).matches()) {
            throw new IllegalArgumentException(label + " 不合法: '" + value
                    + "'，只允许小写字母、数字和中划线，且以字母或数字开头和结尾，最长 63 个字符（如 billing-service）");
        }
        return value;
    }

    /**
     * 校验 Java 包名。
     *
     * @param value 输入值
     * @param label 参数说明（用于错误提示）
     * @return 原值
     */
    static String requireJavaPackage(String value, String label) {
        if (!JavaNames.isPackageName(value)) {
            throw new IllegalArgumentException(label + " 不是合法的 Java 包名: '" + value
                    + "'，各段须为合法 Java 标识符且不能是关键字（如 com.acme.order）");
        }
        return value;
    }

    /**
     * 校验 Maven GroupId。
     *
     * @param value 输入值
     * @return 原值
     */
    static String requireGroupId(String value) {
        if (value == null || !GROUP_ID.matcher(value).matches()) {
            throw new IllegalArgumentException("--group-id 不合法: '" + value
                    + "'，只允许字母、数字、下划线、中划线并以点分隔（如 com.acme）");
        }
        return value;
    }

    /**
     * 校验容器镜像引用。
     *
     * @param value 输入值
     * @return 原值
     */
    static String requireImageReference(String value) {
        if (value == null || value.length() > 255 || !IMAGE_REFERENCE.matcher(value).matches()) {
            throw new IllegalArgumentException("--image 不合法: '" + value
                    + "'，应为 [registry[:port]/]repository[:tag][@sha256:digest] 形式，不能含空白、引号等字符"
                    + "（如 registry.example.com/chaos/order-service:1.0.0）");
        }
        return value;
    }

    /**
     * 解析相对路径并确认结果仍位于根目录之内。
     *
     * @param root 根目录
     * @param relative 相对路径
     * @return 规范化后的目标路径
     */
    static Path resolveWithin(Path root, String relative) {
        Path base = root.toAbsolutePath().normalize();
        Path target = base.resolve(relative).normalize();
        if (!target.startsWith(base) || target.equals(base)) {
            throw new IllegalArgumentException("输出路径越出目标目录: " + relative + "（目录: " + base + "）");
        }
        return target;
    }
}
