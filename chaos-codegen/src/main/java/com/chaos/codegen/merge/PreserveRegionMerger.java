package com.chaos.codegen.merge;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 手工代码防覆盖合并器与统一 Diff 预览生成器。
 *
 * <p>增量重生成代码时，自动识别旧文件中位于 {@code // @chaos-preserve-start:<regionId>} 与
 * {@code // @chaos-preserve-end:<regionId>} 之间的手工业务代码，并将其无损注入新生成文件的同名保护区中。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class PreserveRegionMerger {

    private static final Pattern START_MARKER = Pattern.compile(
            "^\\s*(?://\\s*@chaos-preserve-start:([A-Za-z0-9_.-]+)|<!--\\s*@chaos-preserve-start:([A-Za-z0-9_.-]+)\\s*-->)\\s*$");

    private static final Pattern END_MARKER = Pattern.compile(
            "^\\s*(?://\\s*@chaos-preserve-end:([A-Za-z0-9_.-]+)|<!--\\s*@chaos-preserve-end:([A-Za-z0-9_.-]+)\\s*-->)\\s*$");

    private PreserveRegionMerger() {
    }

    private static String regionId(Matcher matcher) {
        String javaRegion = matcher.group(1);
        return javaRegion != null ? javaRegion : matcher.group(2);
    }

    /**
     * 判断源码文本中是否至少包含一个完整的保护区（成对的开始与结束标记）。
     *
     * <p>代码生成器据此区分“生成器产出的文件”与“手工维护的文件”：后者不含保护区，
     * 在保护区合并策略下不得被覆盖。</p>
     *
     * @param content 源码文本，可为 {@code null}
     * @return 至少包含一个完整保护区时返回 {@code true}
     */
    public static boolean hasPreserveRegions(String content) {
        return content != null && !content.isEmpty() && !extractRegions(content).isEmpty();
    }

    /**
     * 返回剔除所有完整保护区内部代码后的文本，保留开始与结束标记行。
     *
     * <p>用于计算“骨架指纹”：只在保护区内部修改的文件，剔除后与生成时的骨架完全一致。
     * 未闭合的开始标记之后的内容原样保留，避免把格式错误的文件误判为未修改。</p>
     *
     * @param content 源码文本，可为 {@code null}
     * @return 剔除保护区内部代码后的文本；输入为 {@code null} 时返回空串
     */
    public static String stripRegionBodies(String content) {
        if (content == null || content.isEmpty()) {
            return "";
        }
        List<String> lines = content.lines().toList();
        List<String> result = new ArrayList<>(lines.size());
        List<String> pending = new ArrayList<>();
        String activeId = null;
        for (String line : lines) {
            if (activeId == null) {
                result.add(line);
                Matcher startMatcher = START_MARKER.matcher(line);
                if (startMatcher.matches()) {
                    activeId = regionId(startMatcher);
                    pending.clear();
                }
                continue;
            }
            Matcher endMatcher = END_MARKER.matcher(line);
            if (endMatcher.matches() && activeId.equals(regionId(endMatcher))) {
                result.add(line);
                activeId = null;
                pending.clear();
            } else {
                pending.add(line);
            }
        }
        // 未闭合的保护区不是合法保护区，其后的内容必须参与指纹计算
        result.addAll(pending);
        return String.join("\n", result);
    }

    /**
     * 将已存在源码中的手工保护区合并进新生成的模板内容。
     *
     * @param existingContent 磁盘上已有的文件内容（不存在时可为 {@code null}）
     * @param generatedContent 新渲染出的文件内容
     * @return 合并保护区后的最终源码文本
     */
    public static String merge(String existingContent, String generatedContent) {
        if (existingContent == null || existingContent.isEmpty() || generatedContent == null) {
            return generatedContent;
        }
        Map<String, List<String>> preservedBlocks = extractRegions(existingContent);
        if (preservedBlocks.isEmpty()) {
            return generatedContent;
        }
        List<String> generatedLines = generatedContent.lines().toList();
        List<String> mergedLines = new ArrayList<>(generatedLines.size() + 8);
        String skippingRegionId = null;
        for (String line : generatedLines) {
            if (skippingRegionId != null) {
                Matcher endMatcher = END_MARKER.matcher(line);
                if (endMatcher.matches() && skippingRegionId.equals(regionId(endMatcher))) {
                    mergedLines.add(line);
                    skippingRegionId = null;
                }
                continue;
            }
            Matcher startMatcher = START_MARKER.matcher(line);
            if (startMatcher.matches()) {
                String regionId = regionId(startMatcher);
                List<String> customLines = preservedBlocks.get(regionId);
                if (customLines != null) {
                    mergedLines.add(line);
                    mergedLines.addAll(customLines);
                    skippingRegionId = regionId;
                    continue;
                }
            }
            mergedLines.add(line);
        }
        String joined = String.join("\n", mergedLines);
        return generatedContent.endsWith("\n") ? joined + "\n" : joined;
    }

    /**
     * 生成简化可读的行级 Unified Diff 文本，供 CLI {@code --dry-run} / {@code --diff} 模式预览变更。
     *
     * @param relativePath 相对文件路径
     * @param before 变更前内容（新文件传空串或 {@code null}）
     * @param after 变更后内容
     * @return 标准 Unified Diff 风格预览字符串
     */
    public static String unifiedDiff(String relativePath, String before, String after) {
        String oldText = before == null ? "" : before;
        String newText = after == null ? "" : after;
        if (oldText.equals(newText)) {
            return "";
        }
        List<String> oldLines = oldText.isEmpty() ? List.of() : oldText.lines().toList();
        List<String> newLines = newText.isEmpty() ? List.of() : newText.lines().toList();
        StringBuilder diff = new StringBuilder();
        diff.append("--- a/").append(relativePath).append('\n');
        diff.append("+++ b/").append(relativePath).append('\n');
        diff.append("@@ -1,").append(oldLines.size()).append(" +1,").append(newLines.size()).append(" @@\n");
        int max = Math.max(oldLines.size(), newLines.size());
        List<String> removals = new ArrayList<>();
        List<String> additions = new ArrayList<>();
        for (int i = 0; i < max; i++) {
            String o = i < oldLines.size() ? oldLines.get(i) : null;
            String n = i < newLines.size() ? newLines.get(i) : null;
            if (o != null && o.equals(n)) {
                flushHunk(diff, removals, additions);
                diff.append(' ').append(o).append('\n');
            } else {
                if (o != null) {
                    removals.add(o);
                }
                if (n != null) {
                    additions.add(n);
                }
            }
        }
        flushHunk(diff, removals, additions);
        return diff.toString();
    }

    private static void flushHunk(StringBuilder diff, List<String> removals, List<String> additions) {
        for (String r : removals) {
            diff.append('-').append(r).append('\n');
        }
        for (String a : additions) {
            diff.append('+').append(a).append('\n');
        }
        removals.clear();
        additions.clear();
    }

    private static Map<String, List<String>> extractRegions(String content) {
        Map<String, List<String>> regions = new LinkedHashMap<>();
        String activeId = null;
        List<String> buffer = new ArrayList<>();
        for (String line : content.lines().toList()) {
            if (activeId == null) {
                Matcher startMatcher = START_MARKER.matcher(line);
                if (startMatcher.matches()) {
                    activeId = regionId(startMatcher);
                    buffer.clear();
                }
            } else {
                Matcher endMatcher = END_MARKER.matcher(line);
                if (endMatcher.matches() && activeId.equals(regionId(endMatcher))) {
                    regions.put(activeId, List.copyOf(buffer));
                    activeId = null;
                    buffer.clear();
                } else {
                    buffer.add(line);
                }
            }
        }
        return regions;
    }
}
