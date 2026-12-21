package com.example.studyroom.domain;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;

/**
 * 时段定义
 * 系统只支持三个固定时段，因此不单独建表，用枚举承载
 */
public enum Slot {

    MORNING("08:00", "12:00"),      // 上午场
    AFTERNOON("13:00", "17:00"),    // 下午场
    EVENING("18:00", "22:00");      // 晚场

    /**
     * 业务时区：时段、签到截止、取消配额、延迟队列全部按它计算
     * 只在这里定义一次，避免同一个系统里出现「配额按东八区、延迟队列按服务器时区」的口径漂移
     */
    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final LocalTime start; // 时段开始
    private final LocalTime end;   // 时段结束

    Slot(String start, String end) {
        this.start = LocalTime.parse(start);
        this.end = LocalTime.parse(end);
    }

    public LocalTime getStart() {
        return start;
    }

    public LocalTime getEnd() {
        return end;
    }

    /** 编码转枚举，非法编码直接抛参数错误 */
    public static Slot of(String code) {        for (Slot s : values()) {
            if (s.name().equalsIgnoreCase(code)) {
                return s;
            }
        }
        throw new com.example.studyroom.common.BizException(
                com.example.studyroom.common.ErrorCode.PARAM_ERROR, "时段编码非法：" + code);
    }

    /**
     * 该时段在指定日期的开始时刻
     * 候补有效期（提前 N 分钟放弃）、递补校验都要按这个时间算，
     * 集中在这里算，避免各处各写一遍 "LocalDateTime.of(date, slot.getStart())"
     */
    public static LocalDateTime startAt(LocalDate date, String code) {
        return LocalDateTime.of(date, of(code).getStart());
    }
}
