package com.example.studyroom.vo;

import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 双 token 响应体
 * 同时用于续签宽限期缓存（序列化进 Redis），因此必须有无参构造
 */
@Data
@NoArgsConstructor
public class TokenPairVO {

    private String accessToken;   // 短时效凭证，请求头携带
    private String refreshToken;  // 长时效凭证，仅用于换新
    private long expiresIn;       // access token 剩余秒数，前端据此提前续签
    private String tokenType;     // 固定 Bearer

    public TokenPairVO(String accessToken, String refreshToken, long expiresIn) {
        this.accessToken = accessToken;
        this.refreshToken = refreshToken;
        this.expiresIn = expiresIn;
        this.tokenType = "Bearer";
    }
}
