package com.chaos.test.architecture.fixture.bad.application.importexport.result;

import com.chaos.test.architecture.fixture.good.domain.model.sample.SampleSpec;

/**
 * 反例：application/importexport/result 直接暴露领域值对象。
 */
public record BadLeakyExportResult(SampleSpec spec) {
}
