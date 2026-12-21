package com.chaos.test.architecture.fixture.good.application.service;

import com.chaos.test.architecture.fixture.good.application.port.SampleQueries;

/**
 * 架构断言测试用合规应用服务。
 */
public class SampleApplicationService {

    private final SampleQueries sampleQueries;

    public SampleApplicationService(SampleQueries sampleQueries) {
        this.sampleQueries = sampleQueries;
    }

    public String summary() {
        return sampleQueries.toString();
    }
}
