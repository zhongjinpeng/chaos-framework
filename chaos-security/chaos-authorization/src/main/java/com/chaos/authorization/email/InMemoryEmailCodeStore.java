package com.chaos.authorization.email;

import com.chaos.authorization.code.InMemoryVerificationCodeStore;
import java.time.Clock;

/**
 * 基于本地内存的邮箱验证码存储（单实例开发与测试环境；生产模式启用邮箱验证码时会被拒绝）。
 *
 * @author Michael
 * @since 4.3.0
 */
public class InMemoryEmailCodeStore extends InMemoryVerificationCodeStore implements EmailCodeStore {

    /**
     * 创建指定容量的内存邮箱验证码存储。
     *
     * @param maxEntries 最大容量
     */
    public InMemoryEmailCodeStore(int maxEntries) {
        super(maxEntries);
    }

    /**
     * 创建支持时钟注入的内存邮箱验证码存储。
     *
     * @param maxEntries 最大容量
     * @param clock 时钟
     */
    public InMemoryEmailCodeStore(int maxEntries, Clock clock) {
        super(maxEntries, clock);
    }
}
