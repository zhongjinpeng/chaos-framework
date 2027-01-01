package com.chaos.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * {@code chaos doctor} 的存量问题清单：清单里的问题不再报告，只拦住新增的。
 *
 * <p>每行是“个数、制表符、问题”。问题不含行号，因此改动文件的其他位置不影响匹配；同一文件里同样的问题按个数比较，
 * 多出来的才算新增。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
final class DoctorBaseline {

    private static final Pattern LINE_NUMBER = Pattern.compile("(\\.java):\\d+ ");

    private DoctorBaseline() {
    }

    /**
     * 去掉清单中已有的问题。
     *
     * @param issues 本次检查的全部问题
     * @param baseline 清单文件
     * @return 新增的问题，保持原有顺序
     * @throws IOException 清单文件不存在或无法读取
     */
    static List<String> filterNew(List<String> issues, Path baseline) throws IOException {
        Map<String, Integer> allowed = read(baseline);
        List<String> added = new ArrayList<>();
        for (String issue : issues) {
            String key = key(issue);
            int left = allowed.getOrDefault(key, 0);
            if (left > 0) {
                allowed.put(key, left - 1);
            } else {
                added.add(issue);
            }
        }
        return added;
    }

    /** 清单里已经修复的问题个数，用来提示更新清单。 */
    static int countFixed(List<String> issues, Path baseline) throws IOException {
        Map<String, Integer> current = count(issues);
        return read(baseline).entrySet().stream()
                .mapToInt(entry -> Math.max(0, entry.getValue() - current.getOrDefault(entry.getKey(), 0))).sum();
    }

    /** 把本次的全部问题写成清单，按内容排序。 */
    static void write(List<String> issues, Path baseline) throws IOException {
        StringBuilder content = new StringBuilder("# chaos doctor 的存量问题，由 --write-baseline 生成；只应减少，不要手工增加\n");
        count(issues).forEach((issue, count) -> content.append(count).append('\t').append(issue).append('\n'));
        Files.writeString(baseline, content, StandardCharsets.UTF_8);
    }

    private static Map<String, Integer> count(List<String> issues) {
        Map<String, Integer> counts = new TreeMap<>();
        issues.forEach(issue -> counts.merge(key(issue), 1, Integer::sum));
        return counts;
    }

    private static Map<String, Integer> read(Path baseline) throws IOException {
        Map<String, Integer> counts = new HashMap<>();
        for (String line : Files.readAllLines(baseline, StandardCharsets.UTF_8)) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            int tab = line.indexOf('\t');
            if (tab < 1) {
                throw new IllegalArgumentException("清单格式不正确: " + line);
            }
            counts.merge(line.substring(tab + 1), Integer.parseInt(line.substring(0, tab)), Integer::sum);
        }
        return counts;
    }

    private static String key(String issue) {
        return LINE_NUMBER.matcher(issue.replace('\\', '/')).replaceFirst("$1 ");
    }
}
