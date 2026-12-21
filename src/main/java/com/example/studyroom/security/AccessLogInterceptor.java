package com.example.studyroom.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 访问日志拦截器
 * 只记录「谁、什么时候、调了哪个接口、结果如何、花了多久」，
 * 一行一条，便于排查慢接口和追溯管理员的破坏性操作。
 *
 * 刻意不记录的东西：请求体、Authorization 头、URL 查询串。
 * 前两者会泄漏口令与 token，查询串可能带手机号之类的内容，排障时按 uri + userId 足够定位。
 */
@Component
public class AccessLogInterceptor implements HandlerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(AccessLogInterceptor.class);

    /** 请求属性键：请求开始时间 */
    private static final String ATTR_START = "access.start";

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        request.setAttribute(ATTR_START, System.currentTimeMillis());
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        Object start = request.getAttribute(ATTR_START);
        long cost = start instanceof Long ? System.currentTimeMillis() - (Long) start : -1L;
        // 未登录的请求（login/register）拿不到 userId，记成匿名即可
        Object userId = request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        String uri = request.getRequestURI();

        // 管理端单独一条带 ADMIN_OP 前缀：删库、强制取消这类操作必须留痕
        if (uri.startsWith("/api/admin/")) {
            log.info("ADMIN_OP method={} uri={} status={} userId={} ip={} cost={}ms",
                    request.getMethod(), uri, response.getStatus(),
                    userId == null ? "anonymous" : userId, clientIp(request), cost);
            return;
        }
        log.info("ACCESS method={} uri={} status={} userId={} cost={}ms",
                request.getMethod(), uri, response.getStatus(),
                userId == null ? "anonymous" : userId, cost);
    }

    /**
     * 取客户端地址
     * 不读 X-Forwarded-For：那是客户端可以随便伪造的头，写进日志等于留下假证据；
     * 真的部署在反向代理后面时，由代理层自己记录真实来源即可
     */
    private String clientIp(HttpServletRequest request) {
        return request.getRemoteAddr();
    }
}
