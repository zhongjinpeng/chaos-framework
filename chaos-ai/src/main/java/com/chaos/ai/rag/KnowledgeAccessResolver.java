package com.chaos.ai.rag;

/**
 * 解析当前访问者的检索范围。无法确定租户或身份时必须抛出异常，不能返回更大的范围。
 *
 * @author Michael
 * @since 4.4.0
 */
@FunctionalInterface
public interface KnowledgeAccessResolver {

    /**
     * 当前访问者的检索范围。
     */
    KnowledgeAccess current();
}
