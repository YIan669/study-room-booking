package com.example.studyroom.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.studyroom.common.BizException;
import com.example.studyroom.common.ErrorCode;
import com.example.studyroom.domain.Slot;
import com.example.studyroom.domain.WaitlistRules;
import com.example.studyroom.dto.SlotRequest;
import com.example.studyroom.entity.Reservation;
import com.example.studyroom.entity.Seat;
import com.example.studyroom.entity.Waitlist;
import com.example.studyroom.mapper.ReservationMapper;
import com.example.studyroom.mapper.SeatMapper;
import com.example.studyroom.mapper.WaitlistMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 候补服务：排队、退队、超时放弃，以及座位释放后的递补调度
 */
@Service
public class WaitlistService {

    private static final Logger log = LoggerFactory.getLogger(WaitlistService.class);

    /** 单轮递补最多尝试的候选人数，防止异常情况下无限循环 */
    private static final int MAX_CANDIDATES = 20;

    private final WaitlistMapper waitlistMapper;
    private final SeatMapper seatMapper;
    private final ReservationMapper reservationMapper;
    private final WaitlistPromotionService promotionService;
    private final DelayQueueService delayQueueService;
    private final int expireBeforeMinutes; // 开课前多少分钟候补自动失效
    private final int maxAdvanceDays;      // 最多可提前候补的天数，与直接预约同一份配置

    public WaitlistService(WaitlistMapper waitlistMapper,
                           SeatMapper seatMapper,
                           ReservationMapper reservationMapper,
                           WaitlistPromotionService promotionService,
                           DelayQueueService delayQueueService,
                           @Value("${app.waitlist.expire-before-slot-minutes:30}") int expireBeforeMinutes,
                           @Value("${app.booking.max-advance-days:30}") int maxAdvanceDays) {
        this.waitlistMapper = waitlistMapper;
        this.seatMapper = seatMapper;
        this.reservationMapper = reservationMapper;
        this.promotionService = promotionService;
        this.delayQueueService = delayQueueService;
        this.expireBeforeMinutes = expireBeforeMinutes;
        this.maxAdvanceDays = maxAdvanceDays;
    }

    /**
     * 加入候补队列
     * 两个唯一索引各管一件事：
     *   uk_wait_seat_date_slot_user_flag —— 同一座位同时段不能重复排队
     *   uk_wait_user_date_slot_flag      —— 一人同一时段只能排一个座位
     * 两者都带 active_flag，候补终结后自动失效，不会挡住下一次排队
     */
    @Transactional(rollbackFor = Exception.class)
    public Long join(Long userId, SlotRequest req) {
        Slot slot = Slot.of(req.getSlotCode());
        Seat seat = seatMapper.selectById(req.getSeatId());
        if (seat == null || seat.getStatus() == null || seat.getStatus() != 1) {
            throw new BizException(ErrorCode.SEAT_NOT_FOUND);
        }
        // 座位当前仍空闲时不该排队，直接引导去预约
        if (!isOccupied(seat.getId(), req.getReserveDate(), slot.name())) {
            throw new BizException(ErrorCode.PARAM_ERROR, "该座位当前空闲，请直接预约");
        }
        // 与直接预约同一上限：不能绕过预约上限，用排队把远期座位先占住
        if (req.getReserveDate().isAfter(LocalDate.now(Slot.ZONE).plusDays(maxAdvanceDays))) {
            throw new BizException(ErrorCode.PARAM_ERROR,
                    "最多只能候补 " + maxAdvanceDays + " 天内的座位");
        }
        // 候补有效期 = 时段开始 - expireBeforeMinutes。
        // 已过这个点就不让排队：否则排进去下一秒就被判超时，纯属戏弄用户
        LocalDateTime expireAt = WaitlistRules.expireAt(req.getReserveDate(), slot.name(), expireBeforeMinutes);
        if (LocalDateTime.now(Slot.ZONE).isAfter(expireAt)) {
            throw new BizException(ErrorCode.PARAM_ERROR,
                    "距该时段开始不足 " + expireBeforeMinutes + " 分钟，无法候补");
        }

        Waitlist w = new Waitlist();
        w.setUserId(userId);
        w.setSeatId(seat.getId());
        w.setReserveDate(req.getReserveDate());
        w.setSlotCode(slot.name());
        w.setStatus(0);       // 排队中
        w.setActiveFlag(1);   // 占用唯一键
        try {
            waitlistMapper.insert(w);
        } catch (DuplicateKeyException e) {
            // 撞哪个唯一键，决定提示哪句话；拿不到索引名时按「同座位重复排队」兜底
            String msg = e.getMessage() == null ? "" : e.getMessage();
            if (msg.contains("uk_wait_user_date_slot_flag")) {
                throw new BizException(ErrorCode.WAITLIST_SLOT_CONFLICT);
            }
            throw new BizException(ErrorCode.WAITLIST_DUPLICATE);
        }
        log.info("加入候补 userId={} seatId={} date={} slot={}", userId, seat.getId(),
                req.getReserveDate(), slot.name());
        // 过期任务必须在事务提交后入队：回滚时这条候补不存在，任务也不能留下
        delayQueueService.addWaitlistAfterCommit(w.getId(), expireAt);
        return w.getId();
    }

    /** 退出候补 */
    @Transactional(rollbackFor = Exception.class)
    public void cancel(Long userId, Long waitlistId) {
        int rows = waitlistMapper.casCancel(waitlistId, userId);
        if (rows != 1) {
            throw new BizException(ErrorCode.WAITLIST_NOT_FOUND, "候补记录不存在或已处理");
        }
        // 已退出，过期任务没有意义，顺手摘掉
        delayQueueService.removeWaitlistAfterCommit(waitlistId);
    }

    /**
     * 超时放弃
     * 延迟队列与兜底扫描共用这一个入口：都先复核「是否仍排队中」「是否真过期」，
     * 重复调用由 casExpire 的 status=0 条件挡住。
     *
     * @return true 表示本次真的把它改成了超时状态
     */
    public boolean expireIfDue(Long waitlistId) {
        Waitlist w = waitlistMapper.selectById(waitlistId);
        return w != null && expireIfDue(w);
    }

    /** 重载：调用方已经拿到记录时直接传对象，省一次查询（兜底扫描走这条） */
    public boolean expireIfDue(Waitlist w) {
        if (w.getStatus() == null || w.getStatus() != 0) {
            return false; // 已被递补 / 已退出 / 已处理过
        }
        LocalDateTime expireAt = WaitlistRules.expireAt(
                w.getReserveDate(), w.getSlotCode(), expireBeforeMinutes);
        if (LocalDateTime.now(Slot.ZONE).isBefore(expireAt)) {
            return false; // 兜底扫描可能捞到未到期的记录，这里拦住
        }
        int rows = waitlistMapper.casExpire(w.getId(), WaitlistRules.expireReason(expireBeforeMinutes));
        if (rows == 1) {
            log.info("候补超时自动放弃 waitId={} userId={} seatId={} date={} slot={}",
                    w.getId(), w.getUserId(), w.getSeatId(), w.getReserveDate(), w.getSlotCode());
        }
        return rows == 1;
    }

    /**
     * 座位释放后的递补调度
     * 按 create_time 先来先得逐个尝试，成功一个即停止；
     * 单条失败只标记该条，不中断队列 —— 这是「避免连环错」的关键
     */
    public void promote(Long seatId, LocalDate date, String slotCode) {
        List<Waitlist> candidates = waitlistMapper.pickCandidates(seatId, date, slotCode, MAX_CANDIDATES);
        if (candidates.isEmpty()) {
            return;
        }
        for (Waitlist c : candidates) {
            try {
                // 每条候补独立事务，成功即结束本次递补
                if (promotionService.promoteOne(c.getId())) {
                    return;
                }
            } catch (Exception e) {
                log.warn("候补递补失败 waitId={} reason={}", c.getId(), e.getMessage());
                // 主事务已回滚，用独立事务把该条标记为失败，继续尝试下一位
                try {
                    promotionService.markFailed(c.getId(), e.getMessage());
                } catch (Exception ignore) {
                    log.error("标记候补失败状态时出错 waitId={}", c.getId(), ignore);
                }
            }
        }
    }

    /** 我的候补列表 */
    public List<Waitlist> listMine(Long userId) {
        return waitlistMapper.selectList(Wrappers.<Waitlist>lambdaQuery()
                .eq(Waitlist::getUserId, userId)
                .orderByDesc(Waitlist::getId));
    }

    /** 判断座位在该时段是否仍有有效占用 */
    private boolean isOccupied(Long seatId, LocalDate date, String slotCode) {
        Long cnt = reservationMapper.selectCount(Wrappers.<Reservation>lambdaQuery()
                .eq(Reservation::getSeatId, seatId)
                .eq(Reservation::getReserveDate, date)
                .eq(Reservation::getSlotCode, slotCode)
                .eq(Reservation::getActiveFlag, 1));
        return cnt != null && cnt > 0;
    }
}
