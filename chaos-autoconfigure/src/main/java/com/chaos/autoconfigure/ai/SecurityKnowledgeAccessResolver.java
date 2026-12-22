package com.chaos.autoconfigure.ai;

import com.chaos.ai.rag.KnowledgeAccess;
import com.chaos.ai.rag.KnowledgeAccessResolver;
import com.chaos.ai.rag.KnowledgeReaders;
import com.chaos.security.api.auth.LoginUser;
import com.chaos.security.api.access.AccessSubject;
import com.chaos.security.auth.SecurityUtils;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * 从当前登录用户得到检索范围：用户、角色，以及主体属性 {@code deptId}、{@code deptIds} 中的部门。
 * 没有登录用户，或要求租户但用户没有租户时拒绝检索。
 *
 * @author Michael
 * @since 4.4.0
 */
final class SecurityKnowledgeAccessResolver implements KnowledgeAccessResolver {

    static final String SECURITY_CLASS = "com.chaos.security.auth.SecurityUtils";

    private final Function<LoginUser, AccessSubject> subjects;
    private final boolean tenantRequired;
    private final List<String> unrestrictedRoles;

    SecurityKnowledgeAccessResolver(Function<LoginUser, AccessSubject> subjects, boolean tenantRequired,
                                    List<String> unrestrictedRoles) {
        this.subjects = subjects;
        this.tenantRequired = tenantRequired;
        this.unrestrictedRoles = List.copyOf(unrestrictedRoles);
    }

    @Override
    public KnowledgeAccess current() {
        AccessSubject subject = SecurityUtils.currentUser().map(subjects)
                .orElseThrow(() -> new IllegalStateException("knowledge search requires an authenticated user"));
        String tenantId = subject.tenantId() == null ? "" : subject.tenantId();
        if (tenantRequired && tenantId.isBlank()) {
            throw new IllegalStateException("knowledge search requires a tenant; "
                    + "set chaos.ai.rag.tenant-required=false for single-tenant systems");
        }
        Set<String> readers = new LinkedHashSet<>();
        readers.add(KnowledgeReaders.user(subject.userId()));
        subject.roles().forEach(role -> readers.add(KnowledgeReaders.role(role)));
        addDepartments(readers, subject.attributes().get("deptId"));
        addDepartments(readers, subject.attributes().get("deptIds"));
        return new KnowledgeAccess(tenantId, readers, unrestrictedRoles.stream().anyMatch(subject.roles()::contains));
    }

    private static void addDepartments(Set<String> readers, Object value) {
        if (value instanceof Collection<?> values) {
            values.forEach(item -> addDepartments(readers, item));
        } else if (value != null && !value.toString().isBlank()) {
            readers.add(KnowledgeReaders.dept(value.toString()));
        }
    }
}
