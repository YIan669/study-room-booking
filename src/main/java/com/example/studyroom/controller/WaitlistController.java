package com.example.studyroom.controller;

import com.example.studyroom.common.Result;
import com.example.studyroom.dto.SlotRequest;
import com.example.studyroom.entity.Waitlist;
import com.example.studyroom.security.UserContext;
import com.example.studyroom.service.WaitlistService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 候补接口
 */
@RestController
@RequestMapping("/api/waitlist")
public class WaitlistController {

    private final WaitlistService waitlistService;

    public WaitlistController(WaitlistService waitlistService) {
        this.waitlistService = waitlistService;
    }

    /** 加入候补 */
    @PostMapping
    public Result<Long> join(@Valid @RequestBody SlotRequest req) {
        return Result.ok(waitlistService.join(UserContext.require(), req));
    }

    /** 退出候补 */
    @DeleteMapping("/{id}")
    public Result<Void> cancel(@PathVariable Long id) {
        waitlistService.cancel(UserContext.require(), id);
        return Result.ok();
    }

    /** 我的候补列表 */
    @GetMapping("/my")
    public Result<List<Waitlist>> my() {
        return Result.ok(waitlistService.listMine(UserContext.require()));
    }
}
