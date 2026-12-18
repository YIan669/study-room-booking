package com.example.studyroom.security;

import com.example.studyroom.common.BizException;
import com.example.studyroom.common.ErrorCode;
import io.jsonwebtoken.Claims;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 鉴权拦截器：校验 access token 并写入用户上下文
 */
@Component
public class AuthInterceptor implements HandlerInterceptor {

    private static final String HEADER = "Authorization"; // 标准鉴权头
    private static final String PREFIX = "Bearer ";       // 令牌前缀

    private final JwtService jwtService;

    public AuthInterceptor(JwtService jwtService) {
        this.jwtService = jwtService;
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
        Integer role = claims.get("role", Integer.class);                  // 注入角色，免查库
        UserContext.set(userId, role);
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                               Object handler, Exception ex) {
        UserContext.clear(); // 请求结束必须清理 ThreadLocal
    }
}
