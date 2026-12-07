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
}
