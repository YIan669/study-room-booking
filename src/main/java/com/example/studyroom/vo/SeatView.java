package com.example.studyroom.vo;

import lombok.Data;

/**
 * 座位视图，附带当前时段占用状态
 */
@Data
public class SeatView {

    private Long id;          // 座位 id
    private String roomNo;    // 自习室编号
    private String seatNo;    // 座位编号
    private boolean hasSocket;// 是否有电源
    private boolean occupied; // 该时段是否已被占用
    private boolean mine;     // 是否是自己占的
}
