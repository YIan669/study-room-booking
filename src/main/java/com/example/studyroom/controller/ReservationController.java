package com.example.studyroom.controller;

import com.example.studyroom.common.Result;
import com.example.studyroom.dto.SlotRequest;
import com.example.studyroom.security.UserContext;
import com.example.studyroom.service.ReservationService;
import com.example.studyroom.vo.ReservationView;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

/**
 * 预约接口
 */
@RestController
@RequestMapping("/api/reservations")
public class ReservationController {

    private final ReservationService reservationService;

    public ReservationController(ReservationService reservationService) {
        this.reservationService = reservationService;
    }

    /** 预约座位，占用冲突返回 409 + code 40901 */
    @PostMapping
    public Result<ReservationView> create(@Valid @RequestBody SlotRequest req) {
        return Result.ok(reservationService.create(UserContext.require(), req));
    }

    /** 取消预约，成功后自动触发候补递补 */
    @PutMapping("/{id}/cancel")
    public Result<Void> cancel(@PathVariable Long id) {
        reservationService.cancel(UserContext.require(), id);
        return Result.ok();
    }

    /** 签到 */
    @PutMapping("/{id}/checkin")
    public Result<Void> checkin(@PathVariable Long id) {
        reservationService.checkin(UserContext.require(), id);
        return Result.ok();
    }

    /** 我的预约，可按日期过滤 */
    @GetMapping("/my")
    public Result<List<ReservationView>> my(
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return Result.ok(reservationService.listMine(UserContext.require(), date));
    }
}
