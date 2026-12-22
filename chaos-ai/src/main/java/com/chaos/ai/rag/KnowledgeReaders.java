package com.chaos.ai.rag;

/**
 * 文档可见范围的标识。文档声明允许哪些标识读取，访问者持有其中任意一个即可检索到。
 *
 * @author Michael
 * @since 4.4.0
 */
public final class KnowledgeReaders {

    /** 租户内所有人。 */
    public static final String EVERYONE = "*";

    private KnowledgeReaders() {
    }

    /** 指定用户。 */
    public static String user(String userId) {
        return of("user", userId);
    }

    /** 指定部门。部门层级不自动展开：访问者的可见部门集合应已包含下级部门。 */
    public static String dept(String deptId) {
        return of("dept", deptId);
    }

    /** 指定角色。 */
    public static String role(String role) {
        return of("role", role);
    }

    private static String of(String type, String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(type + " must not be blank");
        }
        return type + ":" + value.trim();
    }
}
