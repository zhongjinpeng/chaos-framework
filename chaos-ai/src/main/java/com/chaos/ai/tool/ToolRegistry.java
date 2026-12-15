package com.chaos.ai.tool;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * 工具注册表，按名称查找。支持延迟加载：Spring 环境下工具 Bean 可能依赖助手本身，首次使用时才收集，避免循环依赖。
 *
 * @author Michael
 * @since 4.1.0
 */
public final class ToolRegistry {

    private final Supplier<? extends Collection<? extends ToolCallback>> source;
    private volatile Map<String, ToolCallback> tools;

    private ToolRegistry(Supplier<? extends Collection<? extends ToolCallback>> source) {
        this.source = source;
    }

    /**
     * 由给定的工具创建。
     *
     * @throws IllegalStateException 工具名称重复
     */
    public static ToolRegistry of(Collection<? extends ToolCallback> tools) {
        List<ToolCallback> copy = List.copyOf(tools);
        ToolRegistry registry = new ToolRegistry(() -> copy);
        registry.tools();
        return registry;
    }

    /**
     * 首次使用时才从 {@code source} 收集工具。
     */
    public static ToolRegistry lazy(Supplier<? extends Collection<? extends ToolCallback>> source) {
        return new ToolRegistry(Objects.requireNonNull(source, "source"));
    }

    /**
     * 空注册表。
     */
    public static ToolRegistry empty() {
        return of(List.of());
    }

    public Optional<ToolCallback> find(String name) {
        return Optional.ofNullable(tools().get(name));
    }

    public Collection<ToolCallback> all() {
        return tools().values();
    }

    /**
     * 按名称选取工具；{@code "*"} 表示全部。
     *
     * @throws IllegalArgumentException 名称不存在
     */
    public List<ToolCallback> select(Collection<String> names) {
        if (names.contains("*")) {
            return List.copyOf(all());
        }
        List<ToolCallback> selected = new ArrayList<>(names.size());
        for (String name : names) {
            selected.add(find(name).orElseThrow(() -> new IllegalArgumentException(
                    "AI tool '" + name + "' is not registered, available: " + tools().keySet())));
        }
        return selected;
    }

    private Map<String, ToolCallback> tools() {
        Map<String, ToolCallback> current = tools;
        if (current == null) {
            synchronized (this) {
                current = tools;
                if (current == null) {
                    Map<String, ToolCallback> loaded = new LinkedHashMap<>();
                    for (ToolCallback tool : source.get()) {
                        ToolCallback previous = loaded.putIfAbsent(tool.spec().name(), tool);
                        if (previous != null) {
                            throw new IllegalStateException("duplicate AI tool name '" + tool.spec().name() + "'");
                        }
                    }
                    current = Collections.unmodifiableMap(loaded);
                    tools = current;
                }
            }
        }
        return current;
    }
}
