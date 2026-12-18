package com.example.studyroom.security;

import com.example.studyroom.common.BizException;
import com.example.studyroom.common.ErrorCode;
import io.jsonwebtoken.Claims;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 管理员拦截器：校验 /api/admin/** 路径的角色权限
 * 用独立拦截器而非在 AuthInterceptor 里塞 if-else，保持职责单一
 */
@Component
public class AdminInterceptor implements HandlerInterceptor {

    private final JwtService jwtService;

    public AdminInterceptor(JwtService jwtService) {
        this.jwtService = jwtService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        String token = header.substring(7).trim();
        Claims claims = jwtService.parse(token, JwtService.TYPE_ACCESS);
        int role = claims.get("role", Integer.class) == null ? 0 : claims.get("role", Integer.class);
        if (role != 1) {
            throw new BizException(ErrorCode.FORBIDDEN, "需要管理员权限");
        }
        return true;
    }
}
