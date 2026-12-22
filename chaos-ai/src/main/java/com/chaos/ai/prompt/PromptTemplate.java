package com.chaos.ai.prompt;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 某个提示词的一个不可变版本。变量写作 {@code {{name}}}。
 *
 * @param name    提示词名称
 * @param version 版本号
 * @param content 模板内容
 * @author Michael
 * @since 4.4.0
 */
public record PromptTemplate(String name, String version, String content) {

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9_.-]{1,64}");

    private static final Pattern VARIABLE = Pattern.compile("\\{\\{\\s*([A-Za-z0-9_.-]+)\\s*}}");

    public PromptTemplate {
        requireIdentifier(name, "name");
        requireIdentifier(version, "version");
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("prompt content must not be blank: " + name + "@" + version);
        }
    }

    /**
     * {@code 名称@版本}，写入 {@code ChatRequest.promptRef} 后可按版本统计成本与效果。
     */
    public String ref() {
        return name + "@" + version;
    }

    /**
     * 模板引用的变量名，按出现顺序。
     */
    public Set<String> variables() {
        Set<String> names = new LinkedHashSet<>();
        Matcher matcher = VARIABLE.matcher(content);
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        return names;
    }

    /**
     * 填充变量。变量值原样插入且不会被再次解析；来自终端用户的内容应放在用户消息里，不要填进系统提示词，
     * 否则用户可以改写系统指令。
     *
     * @throws IllegalArgumentException 缺少变量
     */
    public String render(Map<String, ?> values) {
        Matcher matcher = VARIABLE.matcher(content);
        StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            Object value = values.get(matcher.group(1));
            if (value == null) {
                throw new IllegalArgumentException("missing variable '" + matcher.group(1) + "' for prompt " + ref());
            }
            matcher.appendReplacement(result, Matcher.quoteReplacement(value.toString()));
        }
        return matcher.appendTail(result).toString();
    }

    private static void requireIdentifier(String value, String what) {
        if (!IDENTIFIER.matcher(Objects.requireNonNull(value, what)).matches()) {
            throw new IllegalArgumentException("invalid prompt " + what + ": " + value);
        }
    }
}
