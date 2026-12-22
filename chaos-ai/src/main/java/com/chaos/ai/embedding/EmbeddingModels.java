package com.chaos.ai.embedding;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 按逻辑名称查找向量模型。
 *
 * @author Michael
 * @since 4.4.0
 */
public final class EmbeddingModels implements AutoCloseable {

    private final Map<String, EmbeddingModel> models;
    private final List<AutoCloseable> resources;

    /**
     * @param models    逻辑名称 → 模型
     * @param resources 随注册表一起关闭的资源
     */
    public EmbeddingModels(Map<String, EmbeddingModel> models, List<? extends AutoCloseable> resources) {
        this.models = new LinkedHashMap<>(models);
        this.resources = List.copyOf(resources);
    }

    /**
     * @throws IllegalArgumentException 名称不存在
     */
    public EmbeddingModel get(String name) {
        EmbeddingModel model = models.get(name);
        if (model == null) {
            throw new IllegalArgumentException("embedding model '" + name + "' is not configured, available: " + names());
        }
        return model;
    }

    public Set<String> names() {
        return Set.copyOf(models.keySet());
    }

    @Override
    public void close() {
        for (AutoCloseable resource : resources) {
            try {
                resource.close();
            } catch (Exception e) {
                System.getLogger(EmbeddingModels.class.getName())
                        .log(System.Logger.Level.WARNING, "failed to close embedding model", e);
            }
        }
    }
}
