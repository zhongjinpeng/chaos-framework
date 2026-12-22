package com.chaos.ai.rag;

import java.util.ArrayList;
import java.util.List;

/**
 * 按字符数切分文本，优先在段落、换行、句末处断开，相邻片段保留重叠以免语义被切断。
 *
 * @param maxChars     片段最大字符数
 * @param overlapChars 相邻片段的重叠字符数，必须小于 {@code maxChars} 的一半
 * @author Michael
 * @since 4.4.0
 */
public record TextSplitter(int maxChars, int overlapChars) {

    private static final String[] SEPARATORS = {"\n\n", "\n", "。", "！", "？", "；", ". ", "! ", "? ", "，", ", ", " "};

    public TextSplitter {
        if (maxChars < 50) {
            throw new IllegalArgumentException("maxChars must be at least 50");
        }
        if (overlapChars < 0 || overlapChars * 2 >= maxChars) {
            throw new IllegalArgumentException("overlapChars must be less than half of maxChars");
        }
    }

    /**
     * 切分文本，空白文本返回空列表。
     */
    public List<String> split(String text) {
        List<String> chunks = new ArrayList<>();
        String value = text.replace("\r\n", "\n").strip();
        int start = 0;
        while (start < value.length()) {
            int end = value.length() - start <= maxChars ? value.length() : breakPoint(value, start);
            String chunk = value.substring(start, end).strip();
            if (!chunk.isEmpty()) {
                chunks.add(chunk);
            }
            if (end == value.length()) {
                break;
            }
            start = alignToCodePoint(value, end - overlapChars);
        }
        return chunks;
    }

    /**
     * 在后半段内寻找优先级最高的分隔符；都没有时按长度硬切。
     */
    private int breakPoint(String value, int start) {
        int limit = start + maxChars;
        int earliest = start + maxChars / 2;
        for (String separator : SEPARATORS) {
            int index = value.lastIndexOf(separator, limit - separator.length());
            if (index >= earliest) {
                return index + separator.length();
            }
        }
        return alignToCodePoint(value, limit);
    }

    private static int alignToCodePoint(String value, int index) {
        return Character.isLowSurrogate(value.charAt(index)) && Character.isHighSurrogate(value.charAt(index - 1))
                ? index - 1 : index;
    }
}
