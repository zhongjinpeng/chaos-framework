package com.chaos.ai.support;

import com.chaos.ai.embedding.EmbeddingModel;

import java.util.List;
import java.util.Objects;

/**
 * 转换前先脱敏。索引与查询必须使用同一个模型实例，否则脱敏方式不同会降低命中率。
 *
 * @author Michael
 * @since 4.4.0
 */
public final class MaskingEmbeddingModel implements EmbeddingModel {

    private final EmbeddingModel delegate;
    private final TextMasker masker;

    public MaskingEmbeddingModel(EmbeddingModel delegate, TextMasker masker) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.masker = Objects.requireNonNull(masker, "masker");
    }

    @Override
    public String space() {
        return delegate.space();
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        return delegate.embed(texts.stream().map(masker::mask).toList());
    }
}
