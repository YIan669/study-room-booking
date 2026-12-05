package com.example.studyroom.common;

/**
 * 统一业务错误码
 * code 为业务码（前端判断用），httpStatus 为对应的 HTTP 状态码
 */
public enum ErrorCode {

    // ---------- 通用 ----------
    PARAM_ERROR(40000, "参数不合法", 400),
    UNAUTHORIZED(40100, "未登录或登录已过期", 401),
    TOKEN_INVALID(40101, "凭证无效", 401),
    REFRESH_EXPIRED(40102, "登录状态已失效，请重新登录", 401),
    LOGIN_FAILED(40103, "用户名或密码错误", 401),
    LOGIN_LOCKED(40104, "登录失败次数过多，账号已锁定", 429),
    FORBIDDEN(40300, "无权访问", 403),
    NOT_FOUND(40400, "资源不存在", 404),
    INTERNAL_ERROR(50000, "服务器内部错误", 500),

    // ---------- 用户 ----------
    USER_EXISTS(40904, "用户名已被注册", 409),
    USER_DISABLED(40301, "账号已被禁用", 403),

    // ---------- 座位 / 预约 ----------
    SEAT_NOT_FOUND(40401, "座位不存在或已停用", 404),
    SEAT_OCCUPIED(40901, "该座位在此时段已被占用", 409),
    RESERVATION_NOT_FOUND(40402, "预约记录不存在", 404),
    RESERVATION_STATE_ERROR(40902, "当前预约状态不允许该操作", 409),
    SLOT_CONFLICT(40905, "你在该时段已有一个座位，请先取消原预约", 409),
    CANCEL_QUOTA_EXCEEDED(40906, "本月取消次数已达上限", 409),
    CANCEL_WINDOW_CLOSED(40907, "已进入开课前不可取消时段", 409),
    DATE_ILLEGAL(40001, "预约日期不合法", 400),

    // ---------- 候补 ----------
    WAITLIST_DUPLICATE(40903, "你已在该座位的候补队列中", 409),
    WAITLIST_SLOT_CONFLICT(40908, "你在该时段已排了一个座位，同一时段只能排一个队", 409),
    WAITLIST_NOT_FOUND(40403, "候补记录不存在", 404);

    private final int code;       // 业务码
    private final String message; // 默认提示语
    private final int httpStatus; // HTTP 状态码

    ErrorCode(int code, String message, int httpStatus) {
        this.code = code;
        this.message = message;
        this.httpStatus = httpStatus;
    }

    public int getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }

    public int getHttpStatus() {
        return httpStatus;
    }
}
