package com.chaos.ai.rag;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 按名称获取知识库。
 *
 * @author Michael
 * @since 4.4.0
 */
public final class KnowledgeBases {

    private final Map<String, KnowledgeBase> knowledgeBases;

    public KnowledgeBases(Map<String, KnowledgeBase> knowledgeBases) {
        this.knowledgeBases = new LinkedHashMap<>(knowledgeBases);
    }

    /**
     * 获取知识库。
     *
     * @throws IllegalArgumentException 没有该名称
     */
    public KnowledgeBase get(String name) {
        KnowledgeBase knowledgeBase = knowledgeBases.get(name);
        if (knowledgeBase == null) {
            throw new IllegalArgumentException("unknown knowledge base '" + name + "', available: "
                    + knowledgeBases.keySet());
        }
        return knowledgeBase;
    }

    /**
     * 全部名称。
     */
    public Set<String> names() {
        return Set.copyOf(knowledgeBases.keySet());
    }
}
