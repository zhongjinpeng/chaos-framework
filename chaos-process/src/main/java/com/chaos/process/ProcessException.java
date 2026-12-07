package com.chaos.process;

import com.chaos.core.exception.BizException;

/**
 * 流程操作被拒绝。属于业务拒绝，HTTP 状态见 {@link ProcessErrorCode}。
 *
 * @author Michael
 * @since 1.0.0
 */
public class ProcessException extends BizException {

    /**
     * 使用错误码默认提示创建异常。
     *
     * @param errorCode 错误码
     */
    public ProcessException(ProcessErrorCode errorCode) {
        super(errorCode);
    }

    /**
     * 创建带补充说明的异常。
     *
     * @param errorCode 错误码
     * @param detail 补充说明，追加在默认提示后
     */
    public ProcessException(ProcessErrorCode errorCode, String detail) {
        super(errorCode, errorCode.message() + "：" + detail);
    }
}
