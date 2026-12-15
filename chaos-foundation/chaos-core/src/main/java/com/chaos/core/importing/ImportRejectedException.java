package com.chaos.core.importing;

import com.chaos.core.exception.BizException;
import java.util.Objects;

/**
 * 整份导入文件被拒绝，用于表达与具体行无关的文件级失败。
 *
 * <p>文件解析实现把框架异常转换为该异常，应用层不依赖文件框架的异常类型。</p>
 *
 * <p>继承 {@link BizException}：文件问题属于用户输入错误，未被应用层捕获时由全局异常处理器返回 400、
 * {@link ImportErrorCode} 中对应的错误码与 {@link #userMessage()}，而不是 500。
 * 应用层也可以捕获后转换为自己的错误码。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ImportRejectedException extends BizException {

    /**
     * 文件级失败原因。
     */
    public enum Reason {
        /**
         * 表头与行模型列定义不一致：缺列、多列、改名或换序。
         */
        HEADER_MISMATCH,
        /**
         * 数据行数超过单次导入上限。
         */
        ROW_LIMIT_EXCEEDED,
        /**
         * 工作簿结构损坏、压缩包异常或无法解析。
         */
        UNREADABLE,
        /**
         * 扩展名、文件大小或内容不符合导入要求。
         */
        INVALID_FILE
    }

    private final Reason reason;
    private final int maxRows;
    private final String detail;

    /**
     * 创建不携带行数上限的文件级拒绝异常。
     *
     * @param reason 失败原因
     * @param message 失败说明，用于日志排查，见 {@link #detail()}
     */
    public ImportRejectedException(Reason reason, String message) {
        this(reason, message, 0);
    }

    /**
     * 创建文件级拒绝异常。
     *
     * @param reason 失败原因
     * @param message 失败说明，用于日志排查，见 {@link #detail()}
     * @param maxRows 超限场景下的允许行数，其他场景传 0
     */
    public ImportRejectedException(Reason reason, String message, int maxRows) {
        this(reason, message, maxRows, null);
    }

    /**
     * 创建携带根因的文件级拒绝异常。
     *
     * <p>根因只用于日志排查，不返回给调用方；“无法解析工作簿”可能源于解析实现缺陷，必须保留原始异常才能定位。</p>
     *
     * @param reason 失败原因
     * @param message 失败说明，用于日志排查，见 {@link #detail()}
     * @param maxRows 超限场景下的允许行数，其他场景传 0
     * @param cause 原始异常，可为 {@code null}
     */
    public ImportRejectedException(Reason reason, String message, int maxRows, Throwable cause) {
        super(errorCodeOf(Objects.requireNonNull(reason, "reason 不能为空")), userMessageOf(reason, maxRows), cause);
        this.reason = reason;
        this.maxRows = maxRows;
        this.detail = Objects.requireNonNull(message, "message 不能为空");
    }

    /**
     * 返回文件级失败原因。
     *
     * @return 失败原因
     */
    public Reason reason() {
        return reason;
    }

    /**
     * 返回允许的最大数据行数。
     *
     * @return 行数上限；非超限场景返回 0
     */
    public int maxRows() {
        return maxRows;
    }

    /**
     * 返回可直接展示给用户、且不包含内部实现细节的失败原因。
     *
     * @return 按失败类型生成的中文提示；调用方可直接作为业务异常消息返回
     */
    public String userMessage() {
        return userMessageOf(reason, maxRows);
    }

    /**
     * 返回构造时传入的失败说明，用于日志排查；返回给调用方的是 {@link #userMessage()}。
     *
     * @return 失败说明
     */
    public String detail() {
        return detail;
    }

    private static ImportErrorCode errorCodeOf(Reason reason) {
        return switch (reason) {
            case HEADER_MISMATCH -> ImportErrorCode.IMPORT_HEADER_MISMATCH;
            case ROW_LIMIT_EXCEEDED -> ImportErrorCode.IMPORT_ROW_LIMIT_EXCEEDED;
            case UNREADABLE -> ImportErrorCode.IMPORT_FILE_UNREADABLE;
            case INVALID_FILE -> ImportErrorCode.IMPORT_FILE_INVALID;
        };
    }

    private static String userMessageOf(Reason reason, int maxRows) {
        return switch (reason) {
            case HEADER_MISMATCH -> "导入文件表头与模板不一致，请下载最新模板后重新填写";
            case ROW_LIMIT_EXCEEDED -> "单次导入不能超过 " + maxRows + " 行，请拆分文件后导入";
            case UNREADABLE, INVALID_FILE -> "无法解析工作簿，请使用最新导入模板";
        };
    }
}
