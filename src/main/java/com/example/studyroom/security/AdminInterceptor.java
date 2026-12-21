package com.example.studyroom.security;

import com.example.studyroom.common.BizException;
import com.example.studyroom.common.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 管理员拦截器：校验 /api/admin/** 路径的角色权限
 * 用独立拦截器而非在 AuthInterceptor 里塞 if-else，保持职责单一；
 * 角色直接复用 AuthInterceptor 挂在 request 上的属性，不重复验签
 */
@Component
public class AdminInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        Object role = request.getAttribute(AuthInterceptor.ATTR_ROLE);
        // 没有该属性说明 AuthInterceptor 没通过（正常不会发生，/api/** 已被全量拦截）
        if (!Integer.valueOf(1).equals(role)) {
            throw new BizException(ErrorCode.FORBIDDEN, "需要管理员权限");
        }
        return true;
    }
}
