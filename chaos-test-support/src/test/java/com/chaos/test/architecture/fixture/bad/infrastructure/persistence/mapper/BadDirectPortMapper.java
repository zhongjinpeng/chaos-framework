package com.chaos.test.architecture.fixture.bad.infrastructure.persistence.mapper;

import com.chaos.test.architecture.fixture.bad.application.port.BadSampleStore;

/**
 * 架构断言测试用违规 Mapper（直接继承 application/port 端口接口）。
 */
public interface BadDirectPortMapper extends BadSampleStore {
}
