package com.example.studyroom.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 自然语言查座位请求
 */
@Data
public class NlSearchRequest {

    @NotBlank(message = "查询内容不能为空")
    @Size(max = 200, message = "查询内容不能超过 200 字")
    private String query;
}
