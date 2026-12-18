package com.example.studyroom.security;

import com.example.studyroom.common.BizException;
import com.example.studyroom.common.ErrorCode;
import com.example.studyroom.common.RedisKeys;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * JWT 签发与解析
 * 双 token 设计：
 *   access token  短时效、无状态校验，服务端不存
 *   refresh token 长时效，jti 写入 Redis 白名单，删除即吊销
 */
@Component
public class JwtService {

    /** token 类型声明值，防止用 refresh token 冒充 access token 调业务接口 */
    public static final String TYPE_ACCESS = "access";
    public static final String TYPE_REFRESH = "refresh";

    private final JwtProperties props;          // 配置
    private final StringRedisTemplate redis;    // refresh token 白名单存储
    private final SecretKey key;                // HS256 签名密钥

    public JwtService(JwtProperties props, StringRedisTemplate redis) {
        this.props = props;
        this.redis = redis;
        this.key = buildKey(props.getSecret());
    }

    /** 密钥优先按 Base64 解析，失败则当作明文字节，兼容两种配置习惯 */
    private static SecretKey buildKey(String secret) {
        byte[] bytes;
        try {
            bytes = Decoders.BASE64.decode(secret);
        } catch (Exception ignore) {
            bytes = secret.getBytes(StandardCharsets.UTF_8);
        }
        if (bytes.length < 32) { // HS256 要求 256bit
            throw new IllegalStateException("app.jwt.secret 长度不足 32 字节");
        }
        return Keys.hmacShaKeyFor(bytes);
    }

    /**
     * 签发 access token
     * @param userId   用户主键
     * @param username 登录名，放进 claim 便于前端展示
     * @param role     角色（0 普通用户 / 1 管理员），让拦截器免查库
     */
    public String createAccessToken(Long userId, String username, int role) {
        long now = System.currentTimeMillis();
        return Jwts.builder()
                .subject(String.valueOf(userId))                       // subject 存用户 id
                .id(UUID.randomUUID().toString())                      // jti，access 不落库可忽略
                .claim("type", TYPE_ACCESS)                            // 类型标记
                .claim("username", username)                           // 冗余字段
                .claim("role", role)                                   // 角色，拦截器直接用
                .issuedAt(new Date(now))                               // 签发时间
                .expiration(new Date(now + props.getAccessTtl().toMillis())) // 过期时间
                .signWith(key, Jwts.SIG.HS256)                         // 对称签名
                .compact();
    }

    /**
     * 签发 refresh token，并把 jti 写入 Redis 白名单
     * 白名单的存在即“未吊销”，过期由 Redis TTL 自动清理
     */
    public String createRefreshToken(Long userId) {
        String jti = UUID.randomUUID().toString();               // 唯一标识，作为白名单 key
        long now = System.currentTimeMillis();
        long ttlMillis = props.getRefreshTtl().toMillis();
        String token = Jwts.builder()
                .subject(String.valueOf(userId))
                .id(jti)
                .claim("type", TYPE_REFRESH)
                .issuedAt(new Date(now))
                .expiration(new Date(now + ttlMillis))
                .signWith(key, Jwts.SIG.HS256)
                .compact();
        // 写入白名单：值为 userId，TTL 与 token 有效期一致
        redis.opsForValue().set(RedisKeys.refreshToken(jti),
                String.valueOf(userId), ttlMillis, TimeUnit.MILLISECONDS);
        return token;
    }

    /**
     * 解析并校验 token
     * @param expectedType 期望的类型，类型不符直接判无效
     */
    public Claims parse(String token, String expectedType) {
        Claims claims;
        try {
            claims = Jwts.parser()
                    .verifyWith(key)             // 用同一密钥验签
                    .build()
                    .parseSignedClaims(token)    // 解析并校验签名与过期时间
                    .getPayload();
        } catch (ExpiredJwtException e) {
            // access 过期属于正常流程，抛 401 让前端触发静默续签
            throw new BizException(ErrorCode.UNAUTHORIZED, "凭证已过期");
        } catch (JwtException | IllegalArgumentException e) {
            throw new BizException(ErrorCode.TOKEN_INVALID);
        }
        if (!expectedType.equals(claims.get("type", String.class))) {
            throw new BizException(ErrorCode.TOKEN_INVALID, "凭证类型不匹配");
        }
        return claims;
    }

    /** 吊销 refresh token：删白名单 key */
    public void revokeRefresh(String jti) {
        redis.delete(RedisKeys.refreshToken(jti));
    }

    /** 判断 refresh token 是否仍在白名单内 */
    public boolean isRefreshAlive(String jti) {
        return Boolean.TRUE.equals(redis.hasKey(RedisKeys.refreshToken(jti)));
    }
}
