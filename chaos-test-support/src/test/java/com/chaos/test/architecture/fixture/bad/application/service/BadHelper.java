package com.chaos.test.architecture.fixture.bad.application.service;

/**
 * 架构断言测试用违规公开辅助类（application/service 下非 *ApplicationService 类不得为 public）。
 */
public final class BadHelper {

    private BadHelper() {
    }

    public static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
