package com.chaos.web.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

/**
 * 导入上传校验测试：客户端传错文件应得到 4xx，而不是被当成内部错误返回 500。
 */
class ExcelImportUploadsTest {

    private final ExcelImportUploads uploads = new ExcelImportUploads((filename, input, maxBytes) -> null);

    @Test
    void emptyUploadIsABadRequest() {
        assertThatThrownBy(() -> uploads.stage(new MockMultipartFile("file", "a.xlsx", null, new byte[0])))
                .isInstanceOfSatisfying(BizException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(CommonErrorCode.BAD_REQUEST));
        assertThatThrownBy(() -> uploads.stage(null)).isInstanceOf(BizException.class);
    }

    @Test
    void missingFileNameIsABadRequest() {
        assertThatThrownBy(() -> uploads.stage(new MockMultipartFile("file", "", null, new byte[] {1})))
                .isInstanceOf(BizException.class);
    }

    @Test
    void oversizedUploadIsPayloadTooLarge() {
        assertThatThrownBy(() -> uploads.stage(new MockMultipartFile("file", "a.xlsx", null, new byte[8]), 4))
                .isInstanceOfSatisfying(MaxUploadSizeExceededException.class,
                        ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE));
    }
}
