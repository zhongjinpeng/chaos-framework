package com.chaos.ai.prompt;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 启动时确定内容的只读提示词存储，用于随代码或配置中心发布的提示词。
 *
 * @author Michael
 * @since 4.4.0
 */
public final class InMemoryPromptRepository implements PromptRepository {

    private final Map<String, Map<String, PromptTemplate>> templates = new LinkedHashMap<>();
    private final Map<String, PromptRelease> releases;

    /**
     * @param templates 全部版本
     * @param releases  提示词名称 → 发布状态
     * @throws IllegalArgumentException 版本重复，或发布状态引用了不存在的版本
     */
    public InMemoryPromptRepository(List<PromptTemplate> templates, Map<String, PromptRelease> releases) {
        for (PromptTemplate template : templates) {
            if (this.templates.computeIfAbsent(template.name(), name -> new LinkedHashMap<>())
                    .putIfAbsent(template.version(), template) != null) {
                throw new IllegalArgumentException("duplicate prompt version " + template.ref());
            }
        }
        this.releases = Map.copyOf(releases);
        this.releases.forEach((name, release) -> {
            requireVersion(name, release.activeVersion());
            if (release.candidateVersion() != null) {
                requireVersion(name, release.candidateVersion());
            }
        });
    }

    @Override
    public Optional<PromptTemplate> find(String name, String version) {
        return Optional.ofNullable(templates.getOrDefault(name, Map.of()).get(version));
    }

    @Override
    public Optional<PromptRelease> release(String name) {
        return Optional.ofNullable(releases.get(name));
    }

    @Override
    public List<String> versions(String name) {
        return List.copyOf(templates.getOrDefault(name, Map.of()).keySet());
    }

    private void requireVersion(String name, String version) {
        if (find(name, version).isEmpty()) {
            throw new IllegalArgumentException("prompt " + name + "@" + version + " does not exist, available: "
                    + versions(name));
        }
    }
}
