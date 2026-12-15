package com.chaos.ai.support;

/**
 * 发送给模型前对文本做脱敏。
 *
 * @author Michael
 * @since 4.1.0
 */
@FunctionalInterface
public interface TextMasker {

    /**
     * 返回脱敏后的文本；没有需要处理的内容时原样返回。
     */
    String mask(String text);
}
