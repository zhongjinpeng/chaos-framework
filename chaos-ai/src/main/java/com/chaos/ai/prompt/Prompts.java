package com.chaos.ai.prompt;

import com.chaos.core.annotation.Beta;

import java.util.Objects;

/**
 * 业务代码获取提示词的入口。
 *
 * <pre>
 * PromptTemplate prompt = prompts.get("order-summary", userId);
 * ChatRequest request = ChatRequest.builder().system(prompt.render(Map.of("shop", shopName)))
 *         .promptRef(prompt.ref()).user(question).build();
 * </pre>
 *
 * @author Michael
 * @since 4.4.0
 */
@Beta
public final class Prompts {

    private final PromptRepository repository;

    public Prompts(PromptRepository repository) {
        this.repository = Objects.requireNonNull(repository, "repository");
    }

    /**
     * 当前正式版本。
     *
     * @throws IllegalArgumentException 提示词不存在或未启用
     */
    public PromptTemplate get(String name) {
        return get(name, null);
    }

    /**
     * 按分流键选择正式版本或灰度版本。
     */
    public PromptTemplate get(String name, String rolloutKey) {
        PromptRelease release = repository.release(name).orElseThrow(
                () -> new IllegalArgumentException("prompt '" + name + "' has no active version"));
        return version(name, release.versionFor(name, rolloutKey));
    }

    /**
     * 指定版本，用于评测或问题复现。
     */
    public PromptTemplate version(String name, String version) {
        return repository.find(name, version).orElseThrow(() -> new IllegalArgumentException(
                "prompt " + name + "@" + version + " does not exist, available: " + repository.versions(name)));
    }
}
