package com.example.studyroom.service;

import com.example.studyroom.dto.NlSearchFilter;
import com.example.studyroom.llm.FallbackSeatQueryParser;
import com.example.studyroom.llm.LlmSeatQueryClient;
import com.example.studyroom.vo.NlSearchResult;
import com.example.studyroom.vo.SeatView;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * 自然语言查座位的编排逻辑：
 * 模型成功时采用模型结果，失败/非法时降级到本地解析。
 */
@ExtendWith(MockitoExtension.class)
class NlSearchServiceTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    @Mock
    private LlmSeatQueryClient llmClient;

    @Mock
    private SeatService seatService;

    private NlSearchService service;

    @BeforeEach
    void setUp() {
        service = new NlSearchService(llmClient, new FallbackSeatQueryParser(), seatService);
    }

    @Test
    void usesLlmFilterAndReturnsOnlyAvailableMatchingSeats() {
        LocalDate date = LocalDate.now(ZONE).plusDays(1);
        NlSearchFilter filter = new NlSearchFilter();
        filter.setDate(date);
        filter.setSlotCode("afternoon");
        filter.setHasSocket(true);

        when(llmClient.parse(anyString())).thenReturn(Optional.of(filter));
        when(seatService.listBySlot(eq(date), eq("AFTERNOON"), eq(7L)))
                .thenReturn(List.of(
                        seat(1, true, false),
                        seat(2, true, true),
                        seat(3, false, false)));

        NlSearchResult result = service.search(7L, "明天下午有电源");

        assertEquals("llm", result.getSource());
        assertEquals("AFTERNOON", result.getFilter().getSlotCode());
        assertEquals(List.of(1L), result.getSeats().stream().map(SeatView::getId).toList());
        assertNull(result.getNotice());
    }

    @Test
    void fallsBackWhenLlmUnavailable() {
        when(llmClient.parse(anyString())).thenReturn(Optional.empty());
        when(seatService.listBySlot(any(LocalDate.class), anyString(), anyLong()))
                .thenReturn(List.of(seat(10, true, false)));

        NlSearchResult result = service.search(7L, "明天下午有电源");

        assertEquals("fallback", result.getSource());
        assertNotNull(result.getNotice());
        assertEquals(List.of(10L), result.getSeats().stream().map(SeatView::getId).toList());
    }

    @Test
    void fallsBackWhenLlmReturnsPastDate() {
        NlSearchFilter filter = new NlSearchFilter();
        filter.setDate(LocalDate.now(ZONE).minusDays(1));
        filter.setSlotCode("MORNING");
        when(llmClient.parse(anyString())).thenReturn(Optional.of(filter));
        when(seatService.listBySlot(any(LocalDate.class), anyString(), anyLong()))
                .thenReturn(List.of());

        NlSearchResult result = service.search(7L, "昨天上午");

        assertEquals("fallback", result.getSource());
        assertNotNull(result.getNotice());
    }

    private SeatView seat(long id, boolean hasSocket, boolean occupied) {
        SeatView view = new SeatView();
        view.setId(id);
        view.setRoomNo("A101");
        view.setSeatNo(String.valueOf(id));
        view.setHasSocket(hasSocket);
        view.setOccupied(occupied);
        return view;
    }
}
