package com.chaos.test.architecture.fixture.bad.application.service;

import com.chaos.test.architecture.fixture.good.application.port.SampleQueries;
import com.chaos.test.architecture.fixture.good.domain.model.sample.SampleAggregate;
import java.util.List;

/**
 * 架构断言测试用违规应用服务（多构造器、返回领域模型、协作者字段未按类型小驼峰命名）。
 */
public class BadSampleApplicationService {

    private final SampleQueries queryPort;

    public BadSampleApplicationService(SampleQueries queryPort) {
        this.queryPort = queryPort;
    }

    public BadSampleApplicationService() {
        this(null);
    }

    public List<SampleAggregate> listAggregates() {
        return queryPort == null ? List.of() : List.of(new SampleAggregate());
    }
}
