package com.chaos.process;

import com.chaos.core.annotation.Beta;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 排他网关连线条件：对流程变量求值的简单布尔表达式，随流程定义以文本保存。
 *
 * <p>语法：</p>
 * <ul>
 *     <li>比较：{@code amount > 10000}、{@code level == 'VIP'}、{@code urgent == true}、{@code remark != null}；
 *     运算符 {@code == != > >= < <=}；</li>
 *     <li>组合：{@code &&}、{@code ||}、{@code !}、括号；</li>
 *     <li>变量：流程变量名，支持点号访问嵌套 Map（{@code applicant.level}）；不存在的变量为 {@code null}；</li>
 *     <li>字面量：数字、单引号字符串、{@code true}、{@code false}、{@code null}。</li>
 * </ul>
 * <p>数字按 {@link BigDecimal} 比较（{@code 1 == 1.0} 为真）；大小比较两侧都必须是数字或都是字符串，否则结果为假。
 * 不支持方法调用和任意代码执行，定义来自配置或数据库时也是安全的。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public final class ProcessCondition {

    private final String expression;

    private final Node root;

    private ProcessCondition(String expression, Node root) {
        this.expression = expression;
        this.root = root;
    }

    /**
     * 解析表达式。
     *
     * @param expression 表达式
     * @return 条件
     * @throws IllegalArgumentException 语法错误
     */
    public static ProcessCondition parse(String expression) {
        Objects.requireNonNull(expression, "expression must not be null");
        Parser parser = new Parser(tokenize(expression), expression);
        Node root = parser.or();
        if (!parser.atEnd()) {
            throw new IllegalArgumentException("Unexpected token '" + parser.peek() + "' in condition: " + expression);
        }
        return new ProcessCondition(expression, root);
    }

    /**
     * 对变量求值。
     *
     * @param variables 流程变量
     * @return 条件成立时返回 {@code true}
     */
    public boolean test(Map<String, Object> variables) {
        return truthy(root.evaluate(variables));
    }

    /**
     * 返回原始表达式。
     *
     * @return 表达式
     */
    public String expression() {
        return expression;
    }

    private interface Node {
        Object evaluate(Map<String, Object> variables);
    }

    private static boolean truthy(Object value) {
        return Boolean.TRUE.equals(value);
    }

    private static List<String> tokenize(String expression) {
        List<String> tokens = new ArrayList<>();
        int i = 0;
        while (i < expression.length()) {
            char ch = expression.charAt(i);
            if (Character.isWhitespace(ch)) {
                i++;
            } else if (ch == '\'') {
                int end = expression.indexOf('\'', i + 1);
                if (end < 0) {
                    throw new IllegalArgumentException("Unterminated string in condition: " + expression);
                }
                tokens.add(expression.substring(i, end + 1));
                i = end + 1;
            } else if ("()!".indexOf(ch) >= 0 && !(ch == '!' && next(expression, i) == '=')) {
                tokens.add(String.valueOf(ch));
                i++;
            } else if ("=!<>&|".indexOf(ch) >= 0) {
                String two = i + 1 < expression.length() ? expression.substring(i, i + 2) : "";
                if (List.of("==", "!=", ">=", "<=", "&&", "||").contains(two)) {
                    tokens.add(two);
                    i += 2;
                } else if (ch == '<' || ch == '>') {
                    tokens.add(String.valueOf(ch));
                    i++;
                } else {
                    throw new IllegalArgumentException("Unexpected '" + ch + "' in condition: " + expression);
                }
            } else if (Character.isLetterOrDigit(ch) || ch == '_' || ch == '.' || ch == '-') {
                int start = i;
                while (i < expression.length() && (Character.isLetterOrDigit(expression.charAt(i))
                        || expression.charAt(i) == '_' || expression.charAt(i) == '.'
                        || (expression.charAt(i) == '-' && i == start))) {
                    i++;
                }
                tokens.add(expression.substring(start, i));
            } else {
                throw new IllegalArgumentException("Unexpected '" + ch + "' in condition: " + expression);
            }
        }
        return tokens;
    }

    private static char next(String expression, int index) {
        return index + 1 < expression.length() ? expression.charAt(index + 1) : '\0';
    }

    /**
     * 递归下降解析：or → and → not → comparison → operand。
     */
    private static final class Parser {

        private final List<String> tokens;

        private final String expression;

        private int position;

        Parser(List<String> tokens, String expression) {
            this.tokens = tokens;
            this.expression = expression;
        }

        boolean atEnd() {
            return position >= tokens.size();
        }

        String peek() {
            return atEnd() ? null : tokens.get(position);
        }

        Node or() {
            Node left = and();
            while ("||".equals(peek())) {
                position++;
                Node l = left;
                Node r = and();
                left = variables -> truthy(l.evaluate(variables)) || truthy(r.evaluate(variables));
            }
            return left;
        }

        Node and() {
            Node left = not();
            while ("&&".equals(peek())) {
                position++;
                Node l = left;
                Node r = not();
                left = variables -> truthy(l.evaluate(variables)) && truthy(r.evaluate(variables));
            }
            return left;
        }

        Node not() {
            if ("!".equals(peek())) {
                position++;
                Node operand = not();
                return variables -> !truthy(operand.evaluate(variables));
            }
            return comparison();
        }

        Node comparison() {
            Node left = operand();
            String operator = peek();
            if (operator != null && List.of("==", "!=", ">", ">=", "<", "<=").contains(operator)) {
                position++;
                Node right = operand();
                return variables -> compare(left.evaluate(variables), operator, right.evaluate(variables));
            }
            return left;
        }

        Node operand() {
            String token = peek();
            if (token == null) {
                throw new IllegalArgumentException("Unexpected end of condition: " + expression);
            }
            position++;
            if ("(".equals(token)) {
                Node inner = or();
                if (!")".equals(peek())) {
                    throw new IllegalArgumentException("Missing ')' in condition: " + expression);
                }
                position++;
                return inner;
            }
            if (token.startsWith("'")) {
                String literal = token.substring(1, token.length() - 1);
                return variables -> literal;
            }
            if ("true".equals(token) || "false".equals(token)) {
                Boolean literal = Boolean.valueOf(token);
                return variables -> literal;
            }
            if ("null".equals(token)) {
                return variables -> null;
            }
            if (Character.isDigit(token.charAt(0)) || token.charAt(0) == '-') {
                BigDecimal literal;
                try {
                    literal = new BigDecimal(token);
                } catch (NumberFormatException ex) {
                    throw new IllegalArgumentException("Invalid number '" + token + "' in condition: " + expression, ex);
                }
                return variables -> literal;
            }
            if (!Character.isLetter(token.charAt(0)) && token.charAt(0) != '_') {
                throw new IllegalArgumentException("Unexpected token '" + token + "' in condition: " + expression);
            }
            String[] path = token.split("\\.");
            return variables -> resolve(variables, path);
        }
    }

    private static Object resolve(Map<String, Object> variables, String[] path) {
        Object current = variables;
        for (String segment : path) {
            if (!(current instanceof Map<?, ?> map)) {
                return null;
            }
            current = map.get(segment);
        }
        return current;
    }

    private static boolean compare(Object left, String operator, Object right) {
        BigDecimal leftNumber = number(left);
        BigDecimal rightNumber = number(right);
        if (leftNumber != null && rightNumber != null) {
            int result = leftNumber.compareTo(rightNumber);
            return switch (operator) {
                case "==" -> result == 0;
                case "!=" -> result != 0;
                case ">" -> result > 0;
                case ">=" -> result >= 0;
                case "<" -> result < 0;
                default -> result <= 0;
            };
        }
        if ("==".equals(operator)) {
            return Objects.equals(normalize(left), normalize(right));
        }
        if ("!=".equals(operator)) {
            return !Objects.equals(normalize(left), normalize(right));
        }
        if (left instanceof String leftText && right instanceof String rightText) {
            int result = leftText.compareTo(rightText);
            return switch (operator) {
                case ">" -> result > 0;
                case ">=" -> result >= 0;
                case "<" -> result < 0;
                default -> result <= 0;
            };
        }
        return false;
    }

    private static BigDecimal number(Object value) {
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof Number number) {
            return new BigDecimal(number.toString());
        }
        return null;
    }

    private static Object normalize(Object value) {
        if (value instanceof Enum<?> enumValue) {
            return enumValue.name();
        }
        return value;
    }

    @Override
    public String toString() {
        return expression;
    }
}
