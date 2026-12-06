package com.example.studyroom.llm;

import com.example.studyroom.dto.NlSearchFilter;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 本地关键词解析器的边界：日期、时段、电源、房间号，以及“过去时段自动顺延”。
 * 不依赖 Spring 与外部服务，可在任何环境运行。
 */
class FallbackSeatQueryParserTest {

    private final FallbackSeatQueryParser parser = new FallbackSeatQueryParser();
    private final LocalDateTime now = LocalDateTime.of(2026, 12, 6, 10, 0);

    @Test
    void parsesDateSlotAndSocket() {
        NlSearchFilter filter = parser.parse("帮我找明天下午有电源的座位", now);

        assertEquals(LocalDate.of(2026, 12, 7), filter.getDate());
        assertEquals("AFTERNOON", filter.getSlotCode());
        assertEquals(Boolean.TRUE, filter.getHasSocket());
        assertNull(filter.getRoomNo());
    }

    @Test
    void defaultsToNextFutureSlotWhenUnspecified() {
        NlSearchFilter filter = parser.parse("帮我找个空位", now);

        assertEquals(LocalDate.of(2026, 12, 6), filter.getDate());
        assertEquals("AFTERNOON", filter.getSlotCode(), "10 点时上午已开始，应顺延到下午");
    }

    @Test
    void movesStartedSlotForward() {
        NlSearchFilter filter = parser.parse("今天上午", now);

        assertEquals(LocalDate.of(2026, 12, 6), filter.getDate());
        assertEquals("AFTERNOON", filter.getSlotCode(), "上午已开始，应顺延到下午");
    }

    @Test
    void parsesRoomAndNegativeSocket() {
        NlSearchFilter filter = parser.parse("A101 明天晚上不要电源", now);

        assertEquals("A101", filter.getRoomNo());
        assertEquals(Boolean.FALSE, filter.getHasSocket());
        assertEquals("EVENING", filter.getSlotCode());
        assertEquals(LocalDate.of(2026, 12, 7), filter.getDate());
    }
}
