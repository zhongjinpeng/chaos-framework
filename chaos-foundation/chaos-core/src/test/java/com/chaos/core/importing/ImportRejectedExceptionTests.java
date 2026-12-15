package com.chaos.core.importing;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * 校验文件级导入失败对用户展示的稳定提示。
 */
class ImportRejectedExceptionTests {

  @Test
  void rowLimitMessageShouldContainConfiguredLimit() {
    var exception =
        new ImportRejectedException(
            ImportRejectedException.Reason.ROW_LIMIT_EXCEEDED, "导入数据行数超过单次上限", 5_000);

    assertTrue(exception.userMessage().contains("5000"));
    assertTrue(exception.userMessage().contains("拆分文件"));
  }

  @Test
  void headerMismatchMessageShouldGuideToLatestTemplate() {
    var exception =
        new ImportRejectedException(
            ImportRejectedException.Reason.HEADER_MISMATCH, "导入文件表头与模板不一致");

    assertTrue(exception.userMessage().contains("表头"));
    assertTrue(exception.userMessage().contains("最新模板"));
  }

  @Test
  void shouldBeBusinessRejectionCarryingStableCodeAndUserMessage() {
    var exception =
        new ImportRejectedException(
            ImportRejectedException.Reason.HEADER_MISMATCH, "第 2 列表头为 phone，期望 mobile");

    assertTrue(exception instanceof com.chaos.core.exception.BizException);
    org.junit.jupiter.api.Assertions.assertEquals("IMPORT_HEADER_MISMATCH", exception.errorCode().code());
    // 返回给调用方的是用户提示；内部说明只用于日志
    org.junit.jupiter.api.Assertions.assertEquals(exception.userMessage(), exception.getMessage());
    org.junit.jupiter.api.Assertions.assertEquals("第 2 列表头为 phone，期望 mobile", exception.detail());
    org.junit.jupiter.api.Assertions.assertEquals(
        400, com.chaos.core.exception.ErrorCodeConventions.httpStatus(exception.errorCode().code(), true));
  }
}
