package com.example.studyroom.security;

/**
 * 当前请求的用户上下文
 * 由拦截器在 preHandle 写入、afterCompletion 清理，业务层直接取
 */
public final class UserContext {

    private static final ThreadLocal<Long> USER_HOLDER = new ThreadLocal<>();
    private static final ThreadLocal<Integer> ROLE_HOLDER = new ThreadLocal<>();

    private UserContext() {
    }

    public static void set(Long userId, Integer role) {
        USER_HOLDER.set(userId);
        ROLE_HOLDER.set(role == null ? 0 : role);
    }

    /** 取当前用户 id，取不到说明未登录 */
    public static Long require() {
        Long id = USER_HOLDER.get();
        if (id == null) {
            throw new com.example.studyroom.common.BizException(
                    com.example.studyroom.common.ErrorCode.UNAUTHORIZED);
        }
        return id;
    }

    /** 取当前用户角色（0 普通 / 1 管理员），取不到说明未登录 */
    public static int requireRole() {
        Long id = USER_HOLDER.get();
        if (id == null) {
            throw new com.example.studyroom.common.BizException(
                    com.example.studyroom.common.ErrorCode.UNAUTHORIZED);
        }
        return ROLE_HOLDER.get() == null ? 0 : ROLE_HOLDER.get();
    }

    /** 必须清理，否则线程池复用会导致用户身份串号 */
    public static void clear() {
        USER_HOLDER.remove();
        ROLE_HOLDER.remove();
    }
}
