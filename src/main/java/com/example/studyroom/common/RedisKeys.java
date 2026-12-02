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
}
