package com.example.studyroom.security;

/**
 * 当前请求的用户上下文
 * 由拦截器在 preHandle 写入、afterCompletion 清理，业务层直接取
 */
public final class UserContext {

    private static final ThreadLocal<Long> HOLDER = new ThreadLocal<>();

    private UserContext() {
    }

    public static void set(Long userId) {
        HOLDER.set(userId);
    }

    /** 取当前用户，取不到说明未登录 */
    public static Long require() {
        Long id = HOLDER.get();
        if (id == null) {
            throw new com.example.studyroom.common.BizException(
                    com.example.studyroom.common.ErrorCode.UNAUTHORIZED);
        }
        return id;
    }

    /** 必须清理，否则线程池复用会导致用户身份串号 */
    public static void clear() {
        HOLDER.remove();
    }
}
