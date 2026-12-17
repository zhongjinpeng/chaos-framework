package com.chaos.test.architecture.fixture.good.application.service;

/**
 * 架构断言测试用合规包私有协作类。
 */
final class SampleHelper {

    private SampleHelper() {
    }

    static String normalize(String value) {
        return value == null ? "" : value.trim();
    }
}
