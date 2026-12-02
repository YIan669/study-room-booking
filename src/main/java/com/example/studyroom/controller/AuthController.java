package com.example.studyroom.controller;

import com.example.studyroom.common.Result;
import com.example.studyroom.dto.LoginRequest;
import com.example.studyroom.dto.RefreshRequest;
import com.example.studyroom.dto.RegisterRequest;
import com.example.studyroom.entity.User;
import com.example.studyroom.security.UserContext;
import com.example.studyroom.service.AuthService;
import com.example.studyroom.vo.TokenPairVO;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 认证接口
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    /** 注册 */
    @PostMapping("/register")
    public Result<Long> register(@Valid @RequestBody RegisterRequest req) {
        return Result.ok(authService.register(req));
    }

    /** 登录，返回双 token */
    @PostMapping("/login")
    public Result<TokenPairVO> login(@Valid @RequestBody LoginRequest req) {
        return Result.ok(authService.login(req));
    }

    /** 静默续签：前端在 access 即将过期时调用，用户无感知 */
    @PostMapping("/refresh")
    public Result<TokenPairVO> refresh(@Valid @RequestBody RefreshRequest req) {
        return Result.ok(authService.refresh(req.getRefreshToken()));
    }

    /** 登出，吊销 refresh token */
    @PostMapping("/logout")
    public Result<Void> logout(@Valid @RequestBody RefreshRequest req) {
        authService.logout(req.getRefreshToken());
        return Result.ok();
    }

    /** 当前登录用户信息 */
    @GetMapping("/me")
    public Result<User> me() {
        return Result.ok(authService.currentUser(UserContext.require()));
    }
}
