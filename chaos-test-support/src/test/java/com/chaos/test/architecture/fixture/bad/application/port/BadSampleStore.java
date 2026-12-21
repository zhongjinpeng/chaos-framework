package com.chaos.test.architecture.fixture.bad.application.port;

import com.chaos.test.architecture.fixture.good.application.result.SampleResult;
import java.util.List;

/**
 * 架构断言测试用违规写端口（直接以 application.result 读模型列表作为入参）。
 */
public interface BadSampleStore {

    void saveAll(List<SampleResult> items);
}
