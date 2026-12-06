package com.example.studyroom.controller;

import com.example.studyroom.common.Result;
import com.example.studyroom.dto.NlSearchRequest;
import com.example.studyroom.security.UserContext;
import com.example.studyroom.service.NlSearchService;
import com.example.studyroom.service.SeatService;
import com.example.studyroom.vo.NlSearchResult;
import com.example.studyroom.vo.SeatView;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

/**
 * 座位查询接口
 */
@RestController
@RequestMapping("/api/seats")
public class SeatController {

    private final SeatService seatService;
    private final NlSearchService nlSearchService;

    public SeatController(SeatService seatService, NlSearchService nlSearchService) {
        this.seatService = seatService;
        this.nlSearchService = nlSearchService;
    }

    /**
     * 座位图
     * @param date    预约日期
     * @param slotCode 时段编码
     */
    @GetMapping
    public Result<List<SeatView>> list(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam String slotCode) {
        return Result.ok(seatService.listBySlot(date, slotCode, UserContext.require()));
    }

    /**
     * 自然语言查空位
     * 例：{"query":"帮我找明天下午有电源的空位"}
     * 模型只做条件翻译；未启用或调用失败时自动降级为本地关键词解析
     */
    @PostMapping("/nl-search")
    public Result<NlSearchResult> nlSearch(@Valid @RequestBody NlSearchRequest request) {
        return Result.ok(nlSearchService.search(UserContext.require(), request.getQuery()));
    }
}
