package com.chaos.authorization.captcha;

/**
 * 图形验证码图片生成 SPI。
 *
 * @author Michael
 * @since 1.0.0
 */
@FunctionalInterface
public interface CaptchaImageGenerator {

    /**
     * 生成新的验证码答案及其图片。
     */
    GeneratedCaptchaImage generate();
}
