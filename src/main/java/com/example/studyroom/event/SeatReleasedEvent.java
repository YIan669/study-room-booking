package com.example.studyroom.event;

/**
 * 座位释放事件
 * 由预约取消 / 超时释放后发布，监听方在事务提交后处理候补递补，
 * 保证递补一定发生在座位真正释放之后
 */
public class SeatReleasedEvent {

    private final Long seatId;          // 释放的座位
    private final java.time.LocalDate reserveDate; // 日期
    private final String slotCode;      // 时段

    public SeatReleasedEvent(Long seatId, java.time.LocalDate reserveDate, String slotCode) {
        this.seatId = seatId;
        this.reserveDate = reserveDate;
        this.slotCode = slotCode;
    }

    public Long getSeatId() {
        return seatId;
    }

    public java.time.LocalDate getReserveDate() {
        return reserveDate;
    }

    public String getSlotCode() {
        return slotCode;
    }
}
