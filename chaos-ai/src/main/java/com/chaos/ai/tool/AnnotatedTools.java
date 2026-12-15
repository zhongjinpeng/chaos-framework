package com.chaos.ai.tool;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * 从对象上收集 {@link AiTool} 方法。
 *
 * @author Michael
 * @since 4.1.0
 */
public final class AnnotatedTools {

    private AnnotatedTools() {
    }

    /**
     * 类型（含父类）上是否声明了工具方法。
     */
    public static boolean hasTools(Class<?> type) {
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            for (Method method : current.getDeclaredMethods()) {
                if (method.isAnnotationPresent(AiTool.class)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 收集工具。
     *
     * @param target     调用目标，Spring 环境下为代理对象
     * @param targetType 声明工具方法的类型（代理背后的原始类）
     */
    public static List<ToolCallback> from(Object target, Class<?> targetType) {
        List<ToolCallback> tools = new ArrayList<>();
        for (Class<?> current = targetType; current != null && current != Object.class;
             current = current.getSuperclass()) {
            for (Method method : current.getDeclaredMethods()) {
                if (method.isAnnotationPresent(AiTool.class) && !method.isBridge()) {
                    tools.add(new MethodToolCallback(target, method));
                }
            }
        }
        return tools;
    }

    /**
     * 收集对象自身类型上的工具。
     */
    public static List<ToolCallback> from(Object target) {
        return from(target, target.getClass());
    }
}
