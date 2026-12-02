package com.example.studyroom.dto;

import jakarta.validation.constraints.FutureOrPresent;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.time.LocalDate;

/**
 * 预约 / 候补共用请求体
 */
@Data
public class SlotRequest {

    @NotNull(message = "不能为空")
    private Long seatId;        // 座位 id

    @NotNull(message = "不能为空")
    @FutureOrPresent(message = "不能预约过去的日期")
    private LocalDate reserveDate; // 预约日期

    @NotBlank(message = "不能为空")
    private String slotCode;    // 时段编码：MORNING / AFTERNOON / EVENING
}
