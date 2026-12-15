package com.chaos.core.importing;

import com.chaos.core.exception.ErrorCode;

/**
 * 文件导入被整体拒绝时的错误码，与 {@link ImportRejectedException.Reason} 一一对应。
 *
 * <p>均属于用户上传文件的问题，HTTP 400；不可直接重试，需用户修正文件后重新上传；无需告警。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public enum ImportErrorCode implements ErrorCode {

    /**
     * 表头与模板不一致：缺列、多列、改名或换序。用户应下载最新模板重新填写。
     */
    IMPORT_HEADER_MISMATCH("IMPORT_HEADER_MISMATCH", "import header mismatch"),

    /**
     * 数据行数超过单次导入上限。用户应拆分文件后分批导入。
     */
    IMPORT_ROW_LIMIT_EXCEEDED("IMPORT_ROW_LIMIT_EXCEEDED", "import row limit exceeded"),

    /**
     * 工作簿结构损坏、压缩包异常或无法解析。用户应使用最新模板重新保存文件。
     */
    IMPORT_FILE_UNREADABLE("IMPORT_FILE_UNREADABLE", "import file unreadable"),

    /**
     * 扩展名、文件大小或内容不符合导入要求。用户应检查文件格式与大小。
     */
    IMPORT_FILE_INVALID("IMPORT_FILE_INVALID", "import file invalid");

    private final String code;

    private final String message;

    ImportErrorCode(String code, String message) {
        this.code = code;
        this.message = message;
    }

    /**
     * 返回稳定错误码。
     *
     * @return 错误码
     */
    @Override
    public String code() {
        return code;
    }

    /**
     * 返回默认英文消息。
     *
     * @return 默认消息
     */
    @Override
    public String message() {
        return message;
    }
}
