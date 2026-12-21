package com.example.studyroom.common;

/**
 * Redis key 统一收口，避免散落在各处拼字符串导致命名漂移
 */
public final class RedisKeys {

    private RedisKeys() {
    }

    /** refresh token 白名单：key -> userId，删除即等于吊销 */
    public static String refreshToken(String jti) {
        return "auth:refresh:" + jti;
    }

    /** 续签宽限期缓存：key -> 已签发的新 token 对（JSON） */
    public static String refreshGrace(String jti) {
        return "auth:refresh:grace:" + jti;
    }

    /** 登录失败滑动窗口：ZSet，member 唯一，score 为失败时刻毫秒时间戳 */
    public static String loginFail(String username) {
        return "auth:login:fail:" + username;
    }

    /** 登录锁定标记：存在即锁定，TTL 到期自动解锁 */
    public static String loginLock(String username) {
        return "auth:login:lock:" + username;
    }

    /**
     * 账号禁用标记：存在即拒绝该用户的任何请求
     * TTL 与 access token 同寿命，到期后自然清理，不会无限堆积
     */
    public static String userBanned(Long userId) {
        return "auth:banned:" + userId;
    }
}
