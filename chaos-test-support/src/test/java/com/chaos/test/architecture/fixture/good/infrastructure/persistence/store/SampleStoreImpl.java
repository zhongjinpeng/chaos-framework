package com.chaos.test.architecture.fixture.good.infrastructure.persistence.store;

import com.chaos.test.architecture.fixture.good.application.command.SampleCommand;
import com.chaos.test.architecture.fixture.good.application.port.SampleStore;
import com.chaos.test.architecture.fixture.good.application.result.SampleResult;

/**
 * 架构断言测试用合规端口基础设施实现。
 */
public class SampleStoreImpl implements SampleStore {

    @Override
    public SampleResult save(SampleCommand command) {
        return new SampleResult(command.code());
    }
}
