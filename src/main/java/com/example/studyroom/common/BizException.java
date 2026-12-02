package com.example.studyroom.common;

/**
 * 业务异常
 * 所有可预期的业务失败都抛它，由全局异常处理器统一转成 JSON
 */
public class BizException extends RuntimeException {

    private final ErrorCode errorCode; // 关联的错误码

    public BizException(ErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }

    /** 需要自定义提示语的场景，例如带上冲突的座位号 */
    public BizException(ErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }
}
