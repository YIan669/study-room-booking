package com.example.studyroom.security;

import com.example.studyroom.common.BizException;
import com.example.studyroom.common.ErrorCode;
import com.example.studyroom.common.RedisKeys;
import io.jsonwebtoken.Claims;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 鉴权拦截器：校验 access token 并写入用户上下文
 */
@Component
public class AuthInterceptor implements HandlerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(AuthInterceptor.class);
    private static final String HEADER = "Authorization"; // 标准鉴权头
    private static final String PREFIX = "Bearer ";       // 令牌前缀

    /** 请求属性键：供后续拦截器（管理员校验、访问日志）复用，避免同一 token 验签两次 */
    public static final String ATTR_USER_ID = "auth.userId";
    public static final String ATTR_ROLE = "auth.role";

    private final JwtService jwtService;
    private final StringRedisTemplate redis;              // 用于「禁用即失效」的标记查询

    public AuthInterceptor(JwtService jwtService, StringRedisTemplate redis) {
        this.jwtService = jwtService;
        this.redis = redis;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String header = request.getHeader(HEADER);
        // 缺少令牌或格式不对，直接 401
        if (header == null || !header.startsWith(PREFIX)) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        String token = header.substring(PREFIX.length()).trim();
        Claims claims = jwtService.parse(token, JwtService.TYPE_ACCESS); // 过期或伪造都会抛异常
        Long userId = Long.valueOf(claims.getSubject());                   // 注入用户 id
        // 账号被禁用/删除时管理员写下的标记：让已签发的 access token 立刻失效
        // Redis 抖动时降级放行：封禁最多延迟一个 token 周期生效，总好过全站鉴权一起失败
        try {
            if (Boolean.TRUE.equals(redis.hasKey(RedisKeys.userBanned(userId)))) {
                throw new BizException(ErrorCode.USER_DISABLED);
            }
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("账号禁用标记查询失败，降级放行 userId={}", userId, e);
        }
        Integer role = claims.get("role", Integer.class);                  // 注入角色，免查库
        // 挂到 request 上：AdminInterceptor 与访问日志直接读，不用再解析一次 token
        request.setAttribute(ATTR_USER_ID, userId);
        request.setAttribute(ATTR_ROLE, role);
        UserContext.set(userId, role);
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                               Object handler, Exception ex) {
        UserContext.clear(); // 请求结束必须清理 ThreadLocal
    }
}
