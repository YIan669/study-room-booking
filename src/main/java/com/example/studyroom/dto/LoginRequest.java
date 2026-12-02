package com.example.studyroom.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 登录请求
 */
@Data
public class LoginRequest {

    @NotBlank(message = "不能为空")
    private String username;   // 登录名

    @NotBlank(message = "不能为空")
    private String password;   // 明文密码，服务端用 BCrypt 比对
}
