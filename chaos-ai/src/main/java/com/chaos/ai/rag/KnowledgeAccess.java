package com.chaos.ai.rag;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * 一次检索的访问范围：先按租户隔离，再按可见标识过滤。
 *
 * @param tenantId     租户，单租户系统为空串
 * @param readers      访问者持有的可见标识，总是包含 {@link KnowledgeReaders#EVERYONE}
 * @param unrestricted 是否可见租户内全部文档，仍受租户隔离约束
 * @author Michael
 * @since 4.4.0
 */
public record KnowledgeAccess(String tenantId, Set<String> readers, boolean unrestricted) {

    public KnowledgeAccess {
        Objects.requireNonNull(tenantId, "tenantId");
        Set<String> all = new LinkedHashSet<>(readers == null ? Set.of() : readers);
        all.add(KnowledgeReaders.EVERYONE);
        readers = Set.copyOf(all);
    }

    /**
     * 按可见标识访问。
     */
    public static KnowledgeAccess of(String tenantId, Set<String> readers) {
        return new KnowledgeAccess(tenantId, readers, false);
    }
}
