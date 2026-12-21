package com.example.studyroom.service;

import com.example.studyroom.common.BizException;
import com.example.studyroom.domain.Slot;
import com.example.studyroom.dto.NlSearchFilter;
import com.example.studyroom.llm.FallbackSeatQueryParser;
import com.example.studyroom.llm.LlmSeatQueryClient;
import com.example.studyroom.vo.NlSearchResult;
import com.example.studyroom.vo.SeatView;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

/**
 * 自然语言查座位
 * 模型只负责翻译筛选条件；校验、库存与权限仍由服务端决定。
 * 模型不可用或输出非法时，自动降级到本地关键词解析。
 */
@Service
public class NlSearchService {

    /** 业务时区统一取 Slot.ZONE，不在这里另立一份 */
    private static final ZoneId ZONE = Slot.ZONE;

    private final LlmSeatQueryClient llmClient;
    private final FallbackSeatQueryParser fallbackParser;
    private final SeatService seatService;

    public NlSearchService(LlmSeatQueryClient llmClient,
                           FallbackSeatQueryParser fallbackParser,
                           SeatService seatService) {
        this.llmClient = llmClient;
        this.fallbackParser = fallbackParser;
        this.seatService = seatService;
    }

    public NlSearchResult search(Long userId, String query) {
        LocalDateTime now = LocalDateTime.now(ZONE);

        Optional<NlSearchFilter> parsed = llmClient.parse(query);
        boolean llmUsed = parsed.isPresent() && valid(parsed.get(), now);
        NlSearchFilter filter = llmUsed
                ? normalize(parsed.get())
                : fallbackParser.parse(query, now);

        List<SeatView> seats = seatService.listBySlot(filter.getDate(), filter.getSlotCode(), userId)
                .stream()
                .filter(v -> !v.isOccupied())
                .filter(v -> filter.getHasSocket() == null
                        || v.isHasSocket() == filter.getHasSocket())
                .filter(v -> filter.getRoomNo() == null
                        || filter.getRoomNo().equalsIgnoreCase(v.getRoomNo()))
                .toList();

        return new NlSearchResult(
                filter,
                llmUsed ? "llm" : "fallback",
                seats,
                llmUsed ? null : "智能解析暂不可用，已按关键词为你筛选");
    }

    /** 模型输出必须通过服务端校验才可采用，不信任模型给出的日期与时段 */
    private boolean valid(NlSearchFilter filter, LocalDateTime now) {
        if (filter.getDate() == null || filter.getSlotCode() == null) {
            return false;
        }
        LocalDate today = now.toLocalDate();
        if (filter.getDate().isBefore(today) || filter.getDate().isAfter(today.plusDays(30))) {
            return false;
        }
        Slot slot;
        try {
            slot = Slot.of(filter.getSlotCode());
        } catch (BizException e) {
            return false;
        }
        return LocalDateTime.of(filter.getDate(), slot.getStart()).isAfter(now);
    }

    private NlSearchFilter normalize(NlSearchFilter filter) {
        filter.setSlotCode(Slot.of(filter.getSlotCode()).name());
        if (filter.getRoomNo() != null) {
            String room = filter.getRoomNo().trim();
            filter.setRoomNo(room.isEmpty() ? null : room.toUpperCase());
        }
        return filter;
    }
}
