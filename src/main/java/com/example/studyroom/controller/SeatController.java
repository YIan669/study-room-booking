package com.example.studyroom.controller;

import com.example.studyroom.common.Result;
import com.example.studyroom.security.UserContext;
import com.example.studyroom.service.SeatService;
import com.example.studyroom.vo.SeatView;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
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

    public SeatController(SeatService seatService) {
        this.seatService = seatService;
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
}
