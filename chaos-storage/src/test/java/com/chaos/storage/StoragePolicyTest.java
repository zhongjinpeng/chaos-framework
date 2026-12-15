package com.chaos.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * {@link StoragePolicy} 内容类型白名单测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class StoragePolicyTest {

    /**
     * 回归：image/* 通配曾放行 image/svg+xml，经预签名地址同源直出时形成存储型 XSS。
     */
    @Test
    void wildcardMustNotAllowActiveContentTypes() {
        StoragePolicy policy = new StoragePolicy(1024, Set.of("image/*"));

        assertThat(policy.allowsContentType("image/png")).isTrue();
        assertThat(policy.allowsContentType("image/svg+xml")).isFalse();
        assertThat(policy.allowsContentType("IMAGE/SVG+XML; charset=utf-8")).isFalse();
    }

    /**
     * 显式列出的活动内容类型仍然允许，由业务自行承担风险（例如配合 Content-Disposition: attachment）。
     */
    @Test
    void explicitlyListedActiveContentTypeIsAllowed() {
        StoragePolicy policy = new StoragePolicy(1024, Set.of("image/*", "image/svg+xml"));

        assertThat(policy.allowsContentType("image/svg+xml")).isTrue();
    }

    /**
     * 未配置白名单时普通类型照常放行，但 HTML、SVG 等可执行脚本的类型默认拒绝。
     */
    @Test
    void emptyAllowListStillRejectsActiveContentTypes() {
        StoragePolicy policy = StoragePolicy.unrestricted();

        assertThat(policy.allowsContentType("image/png")).isTrue();
        assertThat(policy.allowsContentType(null)).isTrue();
        assertThat(policy.allowsContentType("text/html; charset=utf-8")).isFalse();
        assertThat(policy.allowsContentType("image/svg+xml")).isFalse();
        assertThat(policy.allowsContentType("application/javascript")).isFalse();
    }

    /**
     * 所有 *+xml 与其他脚本类型同样按可执行内容处理。
     */
    @Test
    void xmlSuffixAndScriptVariantsAreActiveContent() {
        StoragePolicy policy = StoragePolicy.unrestricted();

        assertThat(policy.allowsContentType("application/rss+xml")).isFalse();
        assertThat(policy.allowsContentType("application/atom+xml")).isFalse();
        assertThat(policy.allowsContentType("application/x-javascript")).isFalse();
        assertThat(policy.allowsContentType("text/xsl")).isFalse();
        assertThat(new StoragePolicy(0, Set.of("application/*"))
                .allowsContentType("application/xslt+xml")).isFalse();
    }

    /**
     * contentType 为空时按扩展名推断：OSS 会把 a.html 存成 text/html。
     */
    @Test
    void missingContentTypeIsInferredFromActiveExtension() {
        StoragePolicy policy = StoragePolicy.unrestricted();

        assertThat(policy.allowsUpload(null, "u/evil.HTML")).isFalse();
        assertThat(policy.allowsUpload(" ", "u/logo.svg")).isFalse();
        assertThat(policy.allowsUpload(null, "u/photo.png")).isTrue();
        assertThat(policy.allowsUpload(null, "u.html/readme")).isTrue();
        assertThat(policy.allowsUpload("image/png", "u/evil.html")).isTrue();
        assertThat(new StoragePolicy(0, Set.of("text/html")).allowsUpload(null, "page.html")).isTrue();
    }
}
