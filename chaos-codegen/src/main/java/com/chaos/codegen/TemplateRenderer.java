package com.chaos.codegen;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 自定义代码模板渲染器：变量替换加区块（循环与条件），语法是 Mustache 的一个很小的子集。
 *
 * <ul>
 *     <li>{@code {{name}}}：输出变量值；未知变量原样保留；</li>
 *     <li>{@code {{#name}} ... {{/name}}}：{@code name} 是列表时对每个元素渲染一遍区块（区块内可用元素自己的变量，
 *     找不到时再向外层查找）；{@code name} 是开关时仅在为真时渲染；</li>
 *     <li>{@code {{^name}} ... {{/name}}}：{@code name} 是开关且为假、或是空列表时渲染，常用来输出分隔符，
 *     例如 {@code {{^last}}, {{/last}}}。</li>
 * </ul>
 *
 * <p>安全约束：模板原文只解析一次，先构造成语法树再渲染；变量值、列表元素都只会被原样追加到输出，
 * 永远不会再被当作模板解析。表注释、列注释这类不可信输入里即使写了 {@code {{变量}}} 或区块标记，也只是普通文本。
 * 按上下文转义由变量的提供方负责（如 Javadoc 上下文与字符串字面量上下文各有一个变量）。</p>
 *
 * <p>引用未知名称的区块、未闭合或交叉嵌套的区块都视为模板错误并抛出 {@link IllegalArgumentException}，
 * 不做静默兜底，避免模板写错后生成出残缺代码。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
final class TemplateRenderer {

    private static final Pattern TAG = Pattern.compile("\\{\\{([#^/]?)(\\w+)}}");

    private TemplateRenderer() {
    }

    /**
     * 渲染作用域：一组字符串变量、开关和可循环的列表。
     *
     * @param variables 变量名到已转义的值
     * @param flags 开关名到真假
     * @param lists 列表名到元素作用域
     */
    record Scope(Map<String, String> variables, Map<String, Boolean> flags, Map<String, List<Scope>> lists) {

        /**
         * 创建只有变量的作用域。
         *
         * @param variables 变量名到已转义的值
         * @return 作用域
         */
        static Scope ofVariables(Map<String, String> variables) {
            return new Scope(variables, Map.of(), Map.of());
        }
    }

    /**
     * 渲染模板。
     *
     * @param template 模板原文
     * @param root 根作用域
     * @return 渲染结果
     * @throws IllegalArgumentException 区块未闭合、交叉嵌套或引用了未知名称
     */
    static String render(String template, Scope root) {
        Block tree = parse(template);
        StringBuilder out = new StringBuilder(template.length() + 256);
        Deque<Scope> scopes = new ArrayDeque<>();
        scopes.push(root);
        renderNodes(tree.children, scopes, out);
        return out.toString();
    }

    private static Block parse(String template) {
        Block root = new Block("", false);
        Deque<Block> open = new ArrayDeque<>();
        open.push(root);
        Matcher matcher = TAG.matcher(template);
        int position = 0;
        while (matcher.find()) {
            if (matcher.start() > position) {
                open.peek().children.add(new Text(template.substring(position, matcher.start())));
            }
            position = matcher.end();
            String kind = matcher.group(1);
            String name = matcher.group(2);
            switch (kind) {
                case "#", "^" -> {
                    Block block = new Block(name, "^".equals(kind));
                    open.peek().children.add(block);
                    open.push(block);
                }
                case "/" -> {
                    Block current = open.pop();
                    if (open.isEmpty() || !current.name.equals(name)) {
                        throw new IllegalArgumentException("Template block {{/" + name + "}} does not match "
                                + (open.isEmpty() ? "any open block" : "open block {{#" + current.name + "}}"));
                    }
                }
                default -> open.peek().children.add(new Variable(name, matcher.group()));
            }
        }
        if (position < template.length()) {
            open.peek().children.add(new Text(template.substring(position)));
        }
        if (open.size() != 1) {
            throw new IllegalArgumentException("Template block {{#" + open.peek().name + "}} is not closed");
        }
        return root;
    }

    private static void renderNodes(List<Node> nodes, Deque<Scope> scopes, StringBuilder out) {
        for (Node node : nodes) {
            switch (node) {
                case Text text -> out.append(text.value);
                case Variable variable -> {
                    String value = lookupVariable(variable.name, scopes);
                    out.append(value == null ? variable.raw : value);
                }
                case Block block -> renderBlock(block, scopes, out);
            }
        }
    }

    private static void renderBlock(Block block, Deque<Scope> scopes, StringBuilder out) {
        for (Scope scope : scopes) {
            List<Scope> items = scope.lists().get(block.name);
            if (items != null) {
                if (block.inverted) {
                    if (items.isEmpty()) {
                        renderNodes(block.children, scopes, out);
                    }
                    return;
                }
                for (Scope item : items) {
                    scopes.push(item);
                    renderNodes(block.children, scopes, out);
                    scopes.pop();
                }
                return;
            }
            Boolean flag = scope.flags().get(block.name);
            if (flag != null) {
                if (flag != block.inverted) {
                    renderNodes(block.children, scopes, out);
                }
                return;
            }
        }
        throw new IllegalArgumentException("Template block {{" + (block.inverted ? "^" : "#") + block.name
                + "}} refers to an unknown list or flag");
    }

    private static String lookupVariable(String name, Deque<Scope> scopes) {
        for (Scope scope : scopes) {
            String value = scope.variables().get(name);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private sealed interface Node permits Text, Variable, Block {
    }

    private record Text(String value) implements Node {
    }

    private record Variable(String name, String raw) implements Node {
    }

    private static final class Block implements Node {

        private final String name;

        private final boolean inverted;

        private final List<Node> children = new ArrayList<>();

        private Block(String name, boolean inverted) {
            this.name = name;
            this.inverted = inverted;
        }
    }
}
