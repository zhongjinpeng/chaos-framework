package com.chaos.ai;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 按逻辑名称查找模型。业务代码按场景名（例如 {@code assistant}、{@code sensitive}）取模型，
 * 换厂商只改配置，不改代码。
 *
 * <p>{@link #close()} 会关闭所有实现了 {@link AutoCloseable} 的模型（释放连接池），由容器在关闭时调用。</p>
 *
 * @author Michael
 * @since 4.1.0
 */
public final class ChatModels implements AutoCloseable {

    private final Map<String, ChatModel> models;
    private final String defaultName;
    private final List<AutoCloseable> resources;

    /**
     * @param models      逻辑名称到模型的映射
     * @param defaultName 默认模型名称，可以为 {@code null}（此时只有一个模型时以它为默认）
     */
    public ChatModels(Map<String, ChatModel> models, String defaultName) {
        this(models, defaultName, closeables(models.values()));
    }

    /**
     * 模型经过装饰（回退、配额、观测等）后，多个名称可能共享同一个底层客户端；此时由调用方给出需要关闭的底层资源，
     * {@link #close()} 只关闭它们，每个资源关闭一次。
     *
     * @param models      逻辑名称到模型
     * @param defaultName 默认模型名称，{@code null} 时只有一个模型则取它
     * @param resources   {@link #close()} 时需要关闭的资源
     */
    public ChatModels(Map<String, ChatModel> models, String defaultName,
                      Collection<? extends AutoCloseable> resources) {
        this.models = Collections.unmodifiableMap(new LinkedHashMap<>(models));
        if (defaultName != null && !this.models.containsKey(defaultName)) {
            throw new IllegalArgumentException("default model '" + defaultName + "' is not configured, available: "
                    + this.models.keySet());
        }
        this.defaultName = defaultName != null ? defaultName
                : this.models.size() == 1 ? this.models.keySet().iterator().next() : null;
        this.resources = List.copyOf(resources);
    }

    private static String describe(AutoCloseable resource) {
        return resource instanceof ChatModel model ? "chat model " + model.info().name() : resource.toString();
    }

    private static List<AutoCloseable> closeables(Collection<ChatModel> models) {
        Set<AutoCloseable> unique = Collections.newSetFromMap(new IdentityHashMap<>());
        for (ChatModel model : models) {
            if (model instanceof AutoCloseable closeable) {
                unique.add(closeable);
            }
        }
        return new ArrayList<>(unique);
    }

    /**
     * 按名称获取模型。
     *
     * @throws IllegalArgumentException 名称未配置
     */
    public ChatModel get(String name) {
        ChatModel model = models.get(name);
        if (model == null) {
            throw new IllegalArgumentException("chat model '" + name + "' is not configured, available: "
                    + models.keySet());
        }
        return model;
    }

    /**
     * 按名称查找模型。
     */
    public Optional<ChatModel> find(String name) {
        return Optional.ofNullable(models.get(name));
    }

    /**
     * 默认模型。
     *
     * @throws IllegalStateException 配置了多个模型但没有指定默认模型
     */
    public ChatModel getDefault() {
        if (defaultName == null) {
            throw new IllegalStateException("no default chat model: set chaos.ai.default-model, available: "
                    + models.keySet());
        }
        return models.get(defaultName);
    }

    /**
     * 已配置的模型名称。
     */
    public Set<String> names() {
        return models.keySet();
    }

    /**
     * 关闭持有连接等资源的模型。单个模型关闭失败不影响其它模型，最后统一抛出。
     */
    @Override
    public void close() {
        RuntimeException failure = null;
        for (AutoCloseable resource : resources) {
            try {
                resource.close();
            } catch (Exception e) {
                RuntimeException wrapped = e instanceof RuntimeException runtime ? runtime
                        : new IllegalStateException("failed to close " + describe(resource), e);
                if (failure == null) {
                    failure = wrapped;
                } else {
                    failure.addSuppressed(wrapped);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }
}
