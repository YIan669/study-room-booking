package com.example.studyroom.llm;

import com.example.studyroom.dto.NlSearchFilter;
import com.example.studyroom.domain.Slot;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 本地关键词解析器
 * 作用：模型不可用、超时或输出非法时的确定性降级方案。
 * 只识别少量关键词，不追求理解能力，保证接口永远有结果。
 */
@Component
public class FallbackSeatQueryParser {

    private static final Pattern ISO_DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final Pattern ROOM_NO = Pattern.compile("[A-Za-z]\\d{3}");

    public NlSearchFilter parse(String query, LocalDateTime now) {
        String q = query == null ? "" : query;
        LocalDate date = parseDate(q, now.toLocalDate());
        Slot requested = parseSlot(q);
        LocalDateTime target = nextAvailableStart(now, date, requested);

        NlSearchFilter filter = new NlSearchFilter();
        filter.setDate(target.toLocalDate());
        filter.setSlotCode(slotOf(target.toLocalTime()).name());
        filter.setHasSocket(parseSocket(q));
        filter.setRoomNo(parseRoom(q));
        return filter;
    }

    private LocalDate parseDate(String q, LocalDate today) {
        Matcher m = ISO_DATE.matcher(q);
        if (m.find()) {
            try {
                return LocalDate.parse(m.group());
            } catch (Exception ignore) {
                // 非法日期按关键词继续解析
            }
        }
        if (q.contains("后天")) {
            return today.plusDays(2);
        }
        if (q.contains("明天") || q.contains("明日")) {
            return today.plusDays(1);
        }
        // 没提日期（或明确说今天）时优先看今天；今天时段都开始了会在 nextAvailableStart 里自动顺延到明天
        return today;
    }

    private Slot parseSlot(String q) {
        if (q.contains("上午") || q.contains("早上") || q.contains("早晨")) {
            return Slot.MORNING;
        }
        if (q.contains("下午")) {
            return Slot.AFTERNOON;
        }
        if (q.contains("晚上") || q.contains("傍晚")) {
            return Slot.EVENING;
        }
        return null;
    }

    private Boolean parseSocket(String q) {
        if (q.contains("不需要电源") || q.contains("不要电源") || q.contains("无电源")
                || q.contains("不带电源") || q.contains("不用电源")) {
            return false;
        }
        if (q.contains("电源") || q.contains("插座") || q.contains("充电")) {
            return true;
        }
        return null;
    }

    private String parseRoom(String q) {
        Matcher m = ROOM_NO.matcher(q);
        return m.find() ? m.group().toUpperCase() : null;
    }

    /**
     * 找到第一个尚未开始的时段。
     * 用户指定的时段如果已经开始，就自动顺延，避免返回一个无法预约的过去时段。
     */
    private LocalDateTime nextAvailableStart(LocalDateTime now, LocalDate date, Slot requested) {
        LocalDate today = now.toLocalDate();
        if (date.isBefore(today)) {
            date = today;
        }
        if (requested != null) {
            LocalDateTime start = LocalDateTime.of(date, requested.getStart());
            if (start.isAfter(now)) {
                return start;
            }
        }
        LocalDate day = date;
        for (int i = 0; i < 8; i++, day = day.plusDays(1)) {
            for (Slot slot : Slot.values()) {
                LocalDateTime start = LocalDateTime.of(day, slot.getStart());
                if (start.isAfter(now)) {
                    return start;
                }
            }
        }
        throw new IllegalStateException("未来 8 天内没有可用时段");
    }

    private Slot slotOf(LocalTime start) {
        for (Slot slot : Slot.values()) {
            if (slot.getStart().equals(start)) {
                return slot;
            }
        }
        return Slot.MORNING;
    }
}
