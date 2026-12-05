package com.example.studyroom.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 候补实体，对应 waitlist 表
 * status: 0-排队中 1-已递补 2-已取消 3-递补失败
 */
@Data
@TableName("waitlist")
public class Waitlist {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;           // 候补人
    private Long seatId;           // 座位
    private LocalDate reserveDate; // 预约日期
    private String slotCode;       // 时段编码
    private Integer status;        // 状态
    /**
     * 占用标记：1-在队中，NULL-已终结（已递补/已取消/递补失败）
     * 参与唯一索引 uk_wait_seat_date_slot_user_flag 与 uk_wait_user_date_slot_flag：
     * 置 NULL 后同一组合可以再次排队（MySQL 唯一索引允许多个 NULL）
     */
    private Integer activeFlag;
    private String failReason;     // 递补失败原因
    private LocalDateTime createTime; // 排队时间，递补排序依据
    private LocalDateTime updateTime;
}
