package com.chaos.test.architecture.fixture.good.application.port;

import com.chaos.test.architecture.fixture.good.application.command.SampleCommand;
import com.chaos.test.architecture.fixture.good.application.result.SampleResult;

/**
 * 架构断言测试用合规写端口（入参为 Command，返回值允许为 Result）。
 */
public interface SampleStore {

    SampleResult save(SampleCommand command);
}
