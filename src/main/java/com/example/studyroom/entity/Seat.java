package com.example.studyroom.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 座位实体，对应 seat 表
 */
@Data
@TableName("seat")
public class Seat {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String roomNo;       // 自习室编号
    private String seatNo;       // 座位编号
    private Integer hasSocket;   // 是否有电源 1/0
    private Integer status;      // 1-可用 0-停用
    private LocalDateTime createTime;
}
