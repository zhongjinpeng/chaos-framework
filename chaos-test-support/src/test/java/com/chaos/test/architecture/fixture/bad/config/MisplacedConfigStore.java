package com.chaos.test.architecture.fixture.bad.config;

import com.chaos.test.architecture.fixture.bad.application.port.BadSampleStore;
import com.chaos.test.architecture.fixture.good.application.result.SampleResult;
import java.util.List;

/**
 * 架构断言测试用违规端口实现（单业务包服务的 config 不能实现端口）。
 */
public class MisplacedConfigStore implements BadSampleStore {

    @Override
    public void saveAll(List<SampleResult> items) {
    }
}
