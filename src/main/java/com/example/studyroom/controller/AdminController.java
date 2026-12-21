package com.example.studyroom.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.example.studyroom.common.BizException;
import com.example.studyroom.common.ErrorCode;
import com.example.studyroom.common.Result;
import com.example.studyroom.entity.*;
import com.example.studyroom.mapper.*;
import com.example.studyroom.security.UserContext;
import com.example.studyroom.service.AuthService;
import com.example.studyroom.service.ReservationService;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 管理员控制台
 * 权限由 AdminInterceptor 统一校验（/api/admin/**）
 *
 * 提供真正的 CRUD 能力（面试可演示）：
 *   概览：stats
 *   查询：table（四张表）
 *   座位：新增 / 禁用启用 / 删除   → 管理员管物理资源
 *   用户：禁用启用 / 删除          → 管理员管账号状态
 *   预约：强制取消任意预约          → 管理员介入纠纷
 *   运维：清库（reset）
 */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    /** 单次 SCAN 建议条数与单批删除上限 */
    private static final int SCAN_BATCH = 500;
    /** 管理端表查询的单页上限，防止有人传 size=999999 把库和内存一起打满 */
    private static final int MAX_PAGE_SIZE = 200;

    private final UserMapper userMapper;
    private final SeatMapper seatMapper;
    private final ReservationMapper reservationMapper;
    private final WaitlistMapper waitlistMapper;
    private final ReservationService reservationService;
    private final AuthService authService;
    private final StringRedisTemplate redis;

    public AdminController(UserMapper userMapper,
                           SeatMapper seatMapper,
                           ReservationMapper reservationMapper,
                           WaitlistMapper waitlistMapper,
                           ReservationService reservationService,
                           AuthService authService,
                           StringRedisTemplate redis) {
        this.userMapper = userMapper;
        this.seatMapper = seatMapper;
        this.reservationMapper = reservationMapper;
        this.waitlistMapper = waitlistMapper;
        this.reservationService = reservationService;
        this.authService = authService;
        this.redis = redis;
    }

    /* =========================================================
     *  概览 + 查表
     * ========================================================= */

    @GetMapping("/stats")
    public Result<Map<String, Object>> stats() {
        Map<String, Object> m = new HashMap<>();
        m.put("users", userMapper.selectCount(null));
        m.put("seats", seatMapper.selectCount(null));
        m.put("activeSeats", seatMapper.selectCount(Wrappers.<Seat>lambdaQuery().eq(Seat::getStatus, 1)));
        m.put("reservations", reservationMapper.selectCount(null));
        m.put("activeReservations", reservationMapper.selectCount(
                Wrappers.<Reservation>lambdaQuery().eq(Reservation::getActiveFlag, 1)));
        m.put("waitlists", waitlistMapper.selectCount(null));
        m.put("activeWaitlists", waitlistMapper.selectCount(
                Wrappers.<Waitlist>lambdaQuery().eq(Waitlist::getActiveFlag, 1)));
        return Result.ok(m);
    }

    /**
     * 分页查询四张表
     * 之前是一次 selectList 全表：数据量一上来，接口和浏览器会一起被拖死，
     * 而且管理端表格根本展示不了几万行。size 上限 200，防止有人手动传 size=999999
     */
    @GetMapping("/table")
    public Result<Map<String, Object>> table(@RequestParam String name,
                                             @RequestParam(defaultValue = "1") long page,
                                             @RequestParam(defaultValue = "20") long size) {
        long safePage = Math.max(page, 1);
        long safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        Page<?> result = switch (name) {
            case "user" -> userMapper.selectPage(new Page<>(safePage, safeSize), null);
            case "seat" -> seatMapper.selectPage(new Page<>(safePage, safeSize), null);
            case "reservation" -> reservationMapper.selectPage(new Page<>(safePage, safeSize), null);
            case "waitlist" -> waitlistMapper.selectPage(new Page<>(safePage, safeSize), null);
            default -> throw new BizException(ErrorCode.PARAM_ERROR, "未知表：" + name);
        };
        Map<String, Object> m = new HashMap<>();
        m.put("records", result.getRecords());
        m.put("total", result.getTotal());
        m.put("page", result.getCurrent());
        m.put("size", result.getSize());
        return Result.ok(m);
    }

    /* =========================================================
     *  座位管理：新增 / 改状态 / 删除
     * ========================================================= */

    /** 新增座位（管理员扩充容量）*/
    @PostMapping("/seats")
    public Result<Seat> addSeat(@RequestBody Map<String, Object> body) {
        Seat s = new Seat();
        s.setRoomNo((String) body.get("roomNo"));
        s.setSeatNo((String) body.get("seatNo"));
        s.setHasSocket(body.get("hasSocket") != null ? ((Number) body.get("hasSocket")).intValue() : 0);
        s.setStatus(1);
        seatMapper.insert(s);
        return Result.ok(s);
    }

    /** 禁用/启用座位 */
    @PutMapping("/seats/{id}/status")
    public Result<Map<String, Object>> setSeatStatus(@PathVariable Long id,
                                                     @RequestParam Integer status) {
        Seat s = seatMapper.selectById(id);
        if (s == null) throw new BizException(ErrorCode.NOT_FOUND, "座位不存在");
        s.setStatus(status);
        seatMapper.updateById(s);
        Map<String, Object> m = new HashMap<>();
        m.put("seatId", id); m.put("status", status);
        return Result.ok(m);
    }

    /** 删除座位（有活跃预约/候补时拒绝删，避免级联脏数据）*/
    @Transactional
    @DeleteMapping("/seats/{id}")
    public Result<Map<String, Object>> deleteSeat(@PathVariable Long id) {
        if (seatMapper.selectById(id) == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "座位不存在");
        }
        // 「查是否有活跃预约/候补」和「删除」在同一条 SQL 里，不给并发留插入窗口
        if (seatMapper.deleteIfIdle(id) != 1) {
            throw new BizException(ErrorCode.FORBIDDEN, "该座位仍有活跃预约或候补，不能删除");
        }
        Map<String, Object> m = new HashMap<>();
        m.put("deleted", 1); m.put("seatId", id);
        return Result.ok(m);
    }

    /* =========================================================
     *  用户管理：禁用启用 / 删除
     * ========================================================= */

    /** 禁用/启用用户 */
    @PutMapping("/users/{id}/status")
    public Result<Map<String, Object>> setUserStatus(@PathVariable Long id,
                                                     @RequestParam Integer status) {
        User u = userMapper.selectById(id);
        if (u == null) throw new BizException(ErrorCode.NOT_FOUND, "用户不存在");
        u.setStatus(status);
        userMapper.updateById(u);
        // 同步到 Redis：禁用后立刻生效，不用等他手里的 access token 自然过期
        authService.syncBanState(id, status);
        Map<String, Object> m = new HashMap<>();
        m.put("userId", id); m.put("username", u.getUsername()); m.put("status", status);
        return Result.ok(m);
    }

    /** 删除用户（有活跃预约/候补时拒绝删）*/
    @Transactional
    @DeleteMapping("/users/{id}")
    public Result<Map<String, Object>> deleteUser(@PathVariable Long id) {
        User u = userMapper.selectById(id);
        if (u == null) throw new BizException(ErrorCode.NOT_FOUND, "用户不存在");
        // 防止管理员误删自己：删完 token 立刻失效，连登录都进不来
        if (id.equals(UserContext.require())) {
            throw new BizException(ErrorCode.FORBIDDEN, "不能删除当前登录的管理员账号");
        }
        if (userMapper.deleteIfIdle(id) != 1) {
            throw new BizException(ErrorCode.FORBIDDEN, "该用户仍有活跃预约或候补，不能删除");
        }
        // 人已删除，已签发的 access token 也要立刻作废
        authService.syncBanState(id, 0);
        Map<String, Object> m = new HashMap<>();
        m.put("deleted", 1); m.put("userId", id);
        return Result.ok(m);
    }

    /* =========================================================
     *  预约管理：强制取消任意预约（管理员特权，不受配额限制）
     * ========================================================= */

    @PutMapping("/reservations/{id}/force-cancel")
    public Result<Map<String, Object>> forceCancelReservation(@PathVariable Long id) {
        // 委托给 Service：管理员跳过配额校验，但释放座位后的出队与递补事件必须照走
        reservationService.adminCancel(id);
        Map<String, Object> m = new HashMap<>();
        m.put("reservationId", id); m.put("action", "force_cancel");
        return Result.ok(m);
    }

    /* =========================================================
     *  运维：清库
     * ========================================================= */

    @Transactional
    @DeleteMapping("/reset")
    public Result<Map<String, Object>> reset() {
        int r1 = reservationMapper.delete(null);
        int r2 = waitlistMapper.delete(null);
        int redisDeleted = deleteByPattern("delay:*") + deleteByPattern("auth:login:*");
        Map<String, Object> m = new HashMap<>();
        m.put("reservationsDeleted", r1);
        m.put("waitlistsDeleted", r2);
        m.put("redisKeysDeleted", redisDeleted);
        return Result.ok(m);
    }

    /**
     * 按 pattern 批量删除 key
     * 不用 KEYS：单线程的 Redis 上 KEYS 是 O(N) 且全程阻塞，
     * 线上几十万 key 时会把所有请求一起卡住；SCAN 是增量游标，每次只取一小批。
     * 代价是遍历期间可能重复扫到同一个 key —— 删除本身幂等，重复无害。
     */
    private int deleteByPattern(String pattern) {
        int deleted = 0;
        List<String> batch = new ArrayList<>(SCAN_BATCH);
        ScanOptions options = ScanOptions.scanOptions().match(pattern).count(SCAN_BATCH).build();
        try (Cursor<String> cursor = redis.scan(options)) {
            while (cursor.hasNext()) {
                batch.add(cursor.next());
                if (batch.size() >= SCAN_BATCH) {
                    deleted += deleteBatch(batch);
                }
            }
        }
        return deleted + deleteBatch(batch);
    }

    /** 一次删一批，删完清空缓冲区 */
    private int deleteBatch(List<String> batch) {
        if (batch.isEmpty()) {
            return 0;
        }
        Long removed = redis.delete(batch);
        batch.clear();
        return removed == null ? 0 : removed.intValue();
    }
}
