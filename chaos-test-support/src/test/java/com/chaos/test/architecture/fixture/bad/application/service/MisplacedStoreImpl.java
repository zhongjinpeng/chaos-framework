package com.chaos.test.architecture.fixture.bad.application.service;

import com.chaos.test.architecture.fixture.bad.application.port.BadSampleStore;
import com.chaos.test.architecture.fixture.good.application.result.SampleResult;
import java.util.List;

/**
 * 架构断言测试用违规端口实现（位于 application/service 而非 infrastructure）。
 */
final class MisplacedStoreImpl implements BadSampleStore {

    @Override
    public void saveAll(List<SampleResult> items) {
    }
}
