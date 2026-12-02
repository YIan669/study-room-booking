package com.example.studyroom.vo;

import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 预约视图，拼上座位编号便于前端直接展示
 */
@Data
public class ReservationView {

    private Long id;                        // 预约 id
    private Long seatId;                    // 座位 id
    private String roomNo;                  // 自习室编号
    private String seatNo;                  // 座位编号
    private LocalDate reserveDate;          // 预约日期
    private String slotCode;                // 时段编码
    private LocalDateTime slotStart;        // 时段开始
    private LocalDateTime slotEnd;          // 时段结束
    private LocalDateTime checkinDeadline;  // 签到截止
    private Integer status;                 // 0-待签到 1-已签到 2-已取消 3-已过期
    private Integer source;                 // 0-自主预约 1-候补递补
}
