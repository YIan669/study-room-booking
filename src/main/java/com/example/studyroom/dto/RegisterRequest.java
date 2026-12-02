package com.example.studyroom.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 注册请求
 */
@Data
public class RegisterRequest {

    @NotBlank(message = "不能为空")
    @Pattern(regexp = "^[a-zA-Z0-9_]{4,32}$", message = "只能包含字母数字下划线，长度 4-32")
    private String username;   // 登录名

    @NotBlank(message = "不能为空")
    @Size(min = 6, max = 32, message = "长度需在 6-32 之间")
    private String password;   // 明文密码，落库前加密

    @Size(max = 32, message = "最长 32 个字符")
    private String nickname;   // 昵称，可为空
}
