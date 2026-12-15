package com.chaos.authorization.sms;

import com.chaos.authorization.code.InMemoryVerificationCodeStore;
import java.time.Clock;

/**
 * 基于本地内存的短信验证码存储实现（单实例开发与测试环境）。
 *
 * <p>存储逻辑由 {@link InMemoryVerificationCodeStore} 提供，本类只把它标记为短信渠道的存储。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class InMemorySmsCodeStore extends InMemoryVerificationCodeStore implements SmsCodeStore {

    /**
     * 创建默认容量的内存短信验证码存储。
     */
    public InMemorySmsCodeStore() {
        super();
    }

    /**
     * 创建指定容量的内存短信验证码存储。
     *
     * @param maxEntries 最大容量
     */
    public InMemorySmsCodeStore(int maxEntries) {
        super(maxEntries);
    }

    /**
     * 创建支持时钟注入的内存短信验证码存储。
     *
     * @param maxEntries 最大容量
     * @param clock 时钟
     */
    public InMemorySmsCodeStore(int maxEntries, Clock clock) {
        super(maxEntries, clock);
    }
}
