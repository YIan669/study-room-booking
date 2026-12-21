package com.example.studyroom.config;

import com.example.studyroom.security.AccessLogInterceptor;
import com.example.studyroom.security.AdminInterceptor;
import com.example.studyroom.security.AuthInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Arrays;

/**
 * MVC 配置：注册鉴权拦截器 + 跨域白名单
 * 两层拦截器各司其职：
 *   AuthInterceptor  —— 校验 access token、写入 UserContext（匹配 /api/**）
 *   AdminInterceptor —— 校验管理员角色（匹配 /api/admin/**）
 */
@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    private final AuthInterceptor authInterceptor;
    private final AdminInterceptor adminInterceptor;
    private final AccessLogInterceptor accessLogInterceptor;
    /** 允许跨域的来源白名单，来自 app.cors.allowed-origins；空数组表示完全不放开跨域 */
    private final String[] allowedOrigins;

    public WebMvcConfig(AuthInterceptor authInterceptor,
                        AdminInterceptor adminInterceptor,
                        AccessLogInterceptor accessLogInterceptor,
                        @Value("${app.cors.allowed-origins:}") String allowedOrigins) {
        this.authInterceptor = authInterceptor;
        this.adminInterceptor = adminInterceptor;
        this.accessLogInterceptor = accessLogInterceptor;
        this.allowedOrigins = Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toArray(String[]::new);
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // 0) 访问日志：注册在最外层，鉴权失败（401/403）的请求同样会留下记录
        registry.addInterceptor(accessLogInterceptor)
                .addPathPatterns("/api/**")
                .order(0);

        // 1) 全量鉴权：所有 /api/** 都要验 token
        registry.addInterceptor(authInterceptor)
                .addPathPatterns("/api/**")
                .excludePathPatterns(
                        "/api/auth/login",
                        "/api/auth/register",
                        "/api/auth/refresh",
                        "/api/auth/logout",
                        "/error")
                .order(1);

        // 2) 管理员鉴权：只拦 /api/admin/**，角色复用鉴权拦截器解析的结果
        registry.addInterceptor(adminInterceptor)
                .addPathPatterns("/api/admin/**")
                .order(2);
    }

    /**
     * 跨域：只放行白名单里的来源
     * 不能用 allowedOriginPatterns("*") 配 allowCredentials(true)：
     * 那等于允许任意站点带着用户 cookie 调管理接口，浏览器侧形同没有同源策略
     * 项目自带的 static/index.html 与接口同源，不受这里的限制影响
     */
    @Override
    public void addCorsMappings(CorsRegistry registry) {
        if (allowedOrigins.length == 0) {
            return;
        }
        registry.addMapping("/**")
                .allowedOrigins(allowedOrigins)
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .allowCredentials(true)
                .maxAge(3600);
    }
}
