package com.example.studyroom.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 预约实体，对应 reservation 表
 * status: 0-待签到 1-已签到 2-已取消 3-已过期释放
 */
@Data
@TableName("reservation")
public class Reservation {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;                // 预约人
    private Long seatId;                // 座位
    private LocalDate reserveDate;      // 预约日期
    private String slotCode;            // 时段编码
    private LocalDateTime slotStart;    // 时段开始
    private LocalDateTime slotEnd;      // 时段结束
    private LocalDateTime checkinDeadline; // 签到截止
    private Integer status;             // 状态
    private Integer source;             // 0-自主预约 1-候补递补

    /**
     * 占用标记：1-占用中，NULL-已释放
     * 参与唯一索引 (seat_id, reserve_date, slot_code, active_flag)，
     * 置 NULL 后该组合可以再次被预约（MySQL 唯一索引允许多个 NULL）
     */
    private Integer activeFlag;

    /**
     * 取消时间：仅 status=2（已取消）时非空
     * 月度配额按该字段统计，不能复用 updateTime —— 签到、超时释放都会刷新它
     */
    private LocalDateTime cancelTime;

    /**
     * 取消主体：0-用户主动取消 1-管理员强制取消
     * 月度配额只统计 0：管理员介入纠纷造成的取消不该记在用户头上
     */
    private Integer cancelBy;

    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
