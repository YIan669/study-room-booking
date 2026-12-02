package com.example.studyroom.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 续签 / 登出请求
 */
@Data
public class RefreshRequest {

    @NotBlank(message = "不能为空")
    private String refreshToken; // 上一次登录或续签下发的 refresh token
}
