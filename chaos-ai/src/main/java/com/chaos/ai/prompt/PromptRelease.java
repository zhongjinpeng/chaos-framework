package com.chaos.ai.prompt;

import java.util.Objects;

/**
 * 提示词的发布状态：一个正式版本，可选一个按比例放量的灰度版本。
 *
 * @param activeVersion    正式版本
 * @param candidateVersion 灰度版本，没有时为 {@code null}
 * @param candidatePercent 灰度比例，0 到 100
 * @author Michael
 * @since 4.4.0
 */
public record PromptRelease(String activeVersion, String candidateVersion, int candidatePercent) {

    public PromptRelease {
        Objects.requireNonNull(activeVersion, "activeVersion");
        if (candidatePercent < 0 || candidatePercent > 100) {
            throw new IllegalArgumentException("candidatePercent must be between 0 and 100");
        }
        candidateVersion = candidateVersion == null || candidateVersion.isBlank() ? null : candidateVersion;
        if (candidateVersion == null && candidatePercent > 0) {
            throw new IllegalArgumentException("candidateVersion is required when candidatePercent > 0");
        }
    }

    /**
     * 只有正式版本。
     */
    public static PromptRelease of(String activeVersion) {
        return new PromptRelease(activeVersion, null, 0);
    }

    /**
     * 按分流键选择版本。同一个键总是得到同一个版本，直到比例或版本改变；放量时已进入灰度的键不会退回。
     *
     * @param promptName 提示词名称，参与哈希，使不同提示词的灰度人群互相独立
     * @param rolloutKey 分流键，例如用户 ID 或会话 ID；为空时使用正式版本
     */
    public String versionFor(String promptName, String rolloutKey) {
        if (candidateVersion == null || candidatePercent == 0 || rolloutKey == null || rolloutKey.isBlank()) {
            return activeVersion;
        }
        int hash = (promptName + ":" + rolloutKey).hashCode();
        // String.hashCode 低位分布差，混合后再取模
        hash ^= hash >>> 16;
        hash *= 0x85ebca6b;
        hash ^= hash >>> 13;
        return Math.floorMod(hash, 100) < candidatePercent ? candidateVersion : activeVersion;
    }
}
