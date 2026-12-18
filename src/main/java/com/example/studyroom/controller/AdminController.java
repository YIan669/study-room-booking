package com.example.studyroom.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.studyroom.common.BizException;
import com.example.studyroom.common.ErrorCode;
import com.example.studyroom.common.Result;
import com.example.studyroom.entity.*;
import com.example.studyroom.mapper.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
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

    private final UserMapper userMapper;
    private final SeatMapper seatMapper;
    private final ReservationMapper reservationMapper;
    private final WaitlistMapper waitlistMapper;
    private final StringRedisTemplate redis;

    public AdminController(UserMapper userMapper,
                           SeatMapper seatMapper,
                           ReservationMapper reservationMapper,
                           WaitlistMapper waitlistMapper,
                           StringRedisTemplate redis) {
        this.userMapper = userMapper;
        this.seatMapper = seatMapper;
        this.reservationMapper = reservationMapper;
        this.waitlistMapper = waitlistMapper;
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

    @GetMapping("/table")
    public Result<List<?>> table(@RequestParam String name) {
        return switch (name) {
            case "user" -> Result.ok(userMapper.selectList(null));
            case "seat" -> Result.ok(seatMapper.selectList(null));
            case "reservation" -> Result.ok(reservationMapper.selectList(null));
            case "waitlist" -> Result.ok(waitlistMapper.selectList(null));
            default -> throw new IllegalArgumentException("未知表：" + name);
        };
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
        Long activeRes = reservationMapper.selectCount(
                Wrappers.<Reservation>lambdaQuery().eq(Reservation::getSeatId, id).eq(Reservation::getActiveFlag, 1));
        Long activeWait = waitlistMapper.selectCount(
                Wrappers.<Waitlist>lambdaQuery().eq(Waitlist::getSeatId, id).eq(Waitlist::getActiveFlag, 1));
        if (activeRes > 0) throw new BizException(ErrorCode.FORBIDDEN, "该座位有活跃预约，不能删除");
        if (activeWait > 0) throw new BizException(ErrorCode.FORBIDDEN, "该座位有活跃候补，不能删除");
        int n = seatMapper.deleteById(id);
        Map<String, Object> m = new HashMap<>();
        m.put("deleted", n); m.put("seatId", id);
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
        Map<String, Object> m = new HashMap<>();
        m.put("userId", id); m.put("username", u.getUsername()); m.put("status", status);
        return Result.ok(m);
    }

    /** 删除用户（有活跃预约/候补时拒绝删）*/
    @Transactional
    @DeleteMapping("/users/{id}")
    public Result<Map<String, Object>> deleteUser(@PathVariable Long id) {
        Long activeRes = reservationMapper.selectCount(
                Wrappers.<Reservation>lambdaQuery().eq(Reservation::getUserId, id).eq(Reservation::getActiveFlag, 1));
        Long activeWait = waitlistMapper.selectCount(
                Wrappers.<Waitlist>lambdaQuery().eq(Waitlist::getUserId, id).eq(Waitlist::getActiveFlag, 1));
        if (activeRes > 0) throw new BizException(ErrorCode.FORBIDDEN, "该用户有活跃预约，不能删除");
        if (activeWait > 0) throw new BizException(ErrorCode.FORBIDDEN, "该用户有活跃候补，不能删除");
        int n = userMapper.deleteById(id);
        Map<String, Object> m = new HashMap<>();
        m.put("deleted", n); m.put("userId", id);
        return Result.ok(m);
    }

    /* =========================================================
     *  预约管理：强制取消任意预约（管理员特权，不受配额限制）
     * ========================================================= */

    @PutMapping("/reservations/{id}/force-cancel")
    public Result<Map<String, Object>> forceCancelReservation(@PathVariable Long id) {
        Reservation r = reservationMapper.selectById(id);
        if (r == null) throw new BizException(ErrorCode.NOT_FOUND, "预约不存在");
        if (r.getActiveFlag() == null || r.getActiveFlag() != 1) {
            throw new BizException(ErrorCode.FORBIDDEN, "该预约已终结");
        }
        // 不走普通用户取消的「配额校验 + 状态校验」——管理员特权直接 UPDATE
        reservationMapper.casCancel(id, r.getUserId(), LocalDateTime.now());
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
        Long redisDel = redis.delete(redis.keys("delay:*"));
        Long loginDel = redis.delete(redis.keys("auth:login:*"));
        Map<String, Object> m = new HashMap<>();
        m.put("reservationsDeleted", r1);
        m.put("waitlistsDeleted", r2);
        m.put("redisKeysDeleted", (redisDel == null ? 0 : redisDel) + (loginDel == null ? 0 : loginDel));
        return Result.ok(m);
    }
}
