package com.example.studyroom.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 全局异常处理
 * 任何异常都在这里收敛为统一响应体，绝不把堆栈抛给前端
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /** 业务异常：按错误码映射 HTTP 状态 */
    @ExceptionHandler(BizException.class)
    public ResponseEntity<Result<Void>> handleBiz(BizException e) {
        ErrorCode ec = e.getErrorCode();
        return ResponseEntity.status(ec.getHttpStatus())
                .body(Result.fail(ec, e.getMessage()));
    }

    /** 参数校验失败：取第一条字段错误信息返回，便于前端定位 */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Result<Void>> handleValid(MethodArgumentNotValidException e) {
        FieldError first = e.getBindingResult().getFieldError();
        String msg = first == null ? ErrorCode.PARAM_ERROR.getMessage()
                : first.getField() + " " + first.getDefaultMessage();
        return ResponseEntity.status(400).body(Result.fail(ErrorCode.PARAM_ERROR, msg));
    }

    /**
     * 非法参数：调用方传错值属于客户端错误，不该回 500
     * 例如日期格式错误、枚举值不认识；这类异常在业务代码里允许直接抛出
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Result<Void>> handleIllegalArgument(IllegalArgumentException e) {
        return ResponseEntity.status(400).body(Result.fail(ErrorCode.PARAM_ERROR, e.getMessage()));
    }

    /** 唯一索引冲突兜底：正常业务路径已在 service 内单独捕获，这里防止漏网 */
    @ExceptionHandler(DuplicateKeyException.class)
    public ResponseEntity<Result<Void>> handleDuplicate(DuplicateKeyException e) {
        log.warn("唯一索引冲突: {}", e.getMostSpecificCause().getMessage());
        return ResponseEntity.status(409)
                .body(Result.fail(ErrorCode.SEAT_OCCUPIED, "数据已存在，请勿重复提交"));
    }

    /** 未预期异常：记录全栈，对外只返回通用错误 */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<Void>> handleOther(Exception e) {
        log.error("未处理异常", e);
        return ResponseEntity.status(500).body(Result.fail(ErrorCode.INTERNAL_ERROR));
    }
}
