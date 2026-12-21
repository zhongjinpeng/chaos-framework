package com.chaos.test.architecture.fixture.good.application.importexport.port;

import com.chaos.test.architecture.fixture.good.application.result.SampleResult;
import java.util.List;

/**
 * 架构断言测试用导出写出端口（importexport/port 合法接收 Result 导出模型）。
 */
public interface SampleExportWriter {

    byte[] write(List<SampleResult> rows);
}
