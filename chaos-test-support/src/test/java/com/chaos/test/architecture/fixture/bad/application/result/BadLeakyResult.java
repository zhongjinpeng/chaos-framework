package com.chaos.test.architecture.fixture.bad.application.result;

import com.chaos.test.architecture.fixture.good.domain.model.sample.SampleSpec;
import java.util.List;

/**
 * 反例：application/result 直接暴露领域值对象集合。
 */
public record BadLeakyResult(List<SampleSpec> specs) {
}
