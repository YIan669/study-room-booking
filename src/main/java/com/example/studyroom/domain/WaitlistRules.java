package com.example.studyroom.domain;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 候补规则：有效期的计算与文案
 *
 * 抽成静态工具的原因：这条规则被三处用到 ——
 *   join（判断还能不能排）、递补（判断还值不值得递补）、超时任务（判断该不该放弃）。
 * 三处各写一遍时间计算，迟早会出现「排队时说能排、递补时说过期」的自相矛盾。
 */
public final class WaitlistRules {

    private WaitlistRules() {
    }

    /**
     * 候补有效期截止时刻 = 时段开始 - beforeMinutes
     * 留出这段时间是给用户接到递补通知后赶到座位，并赶在开课后 15 分钟内签到
     */
    public static LocalDateTime expireAt(LocalDate date, String slotCode, int beforeMinutes) {
        return Slot.startAt(date, slotCode).minusMinutes(beforeMinutes);
    }

    /** 超时放弃的统一文案，写进 fail_reason，便于事后排查 */
    public static String expireReason(int beforeMinutes) {
        return "排队至开课前 " + beforeMinutes + " 分钟仍未轮到，自动放弃";
    }
}
