package com.example.studyroom.service;

import com.example.studyroom.common.BizException;
import com.example.studyroom.common.ErrorCode;
import com.example.studyroom.domain.Slot;
import com.example.studyroom.domain.WaitlistRules;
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
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 单条候补递补
 * 为什么单独成类：递补必须「一条一个事务」，失败只回滚这一条。
 * 如果所有候补共用一个事务，队首那条冲突会导致整队回滚，这就是所谓「连环错」。
 */
@Service
public class WaitlistPromotionService {

    private static final Logger log = LoggerFactory.getLogger(WaitlistPromotionService.class);

    private final WaitlistMapper waitlistMapper;
    private final ReservationMapper reservationMapper;
    private final SeatMapper seatMapper;
    private final DelayQueueService delayQueueService;
    private final int checkinGraceMinutes;
    private final int expireBeforeMinutes; // 开课前多少分钟候补失效，与排队入口同一份配置

    public WaitlistPromotionService(WaitlistMapper waitlistMapper,
                                    ReservationMapper reservationMapper,
                                    SeatMapper seatMapper,
                                    DelayQueueService delayQueueService,
                                    @Value("${app.booking.checkin-grace-minutes:15}") int checkinGraceMinutes,
                                    @Value("${app.waitlist.expire-before-slot-minutes:30}") int expireBeforeMinutes) {
        this.waitlistMapper = waitlistMapper;
        this.reservationMapper = reservationMapper;
        this.seatMapper = seatMapper;
        this.delayQueueService = delayQueueService;
        this.checkinGraceMinutes = checkinGraceMinutes;
        this.expireBeforeMinutes = expireBeforeMinutes;
    }

    /**
     * 把一条候补转成预约
     * REQUIRES_NEW：独立事务，与调用方事务隔离，失败只影响这一条
     * @return true 表示递补成功
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public boolean promoteOne(Long waitId) {
        // 行锁 + SKIP LOCKED，防止两台实例同时处理同一条候补
        Waitlist w = waitlistMapper.lockById(waitId);
        if (w == null) {
            return false; // 已被其他线程处理
        }
        // 复核候补是否已过期：超时任务可能还没跑到，或 Redis 丢过数据
        // 不拦的话会生成一条 checkin_deadline 已过去的预约，延迟队列下一秒把它判释放，
        // 释放又触发下一位递补 —— 整条队列连环空转，一条也递补不成
        LocalDateTime expireAt = WaitlistRules.expireAt(
                w.getReserveDate(), w.getSlotCode(), expireBeforeMinutes);
        if (LocalDateTime.now(Slot.ZONE).isAfter(expireAt)) {
            waitlistMapper.casExpire(waitId, WaitlistRules.expireReason(expireBeforeMinutes));
            log.info("候补已过有效期，递补终止 waitId={} expireAt={}", waitId, expireAt);
            return false;
        }
        // CAS 抢占：影响行数为 1 才算拿下这条候补
        if (waitlistMapper.casPromote(waitId) != 1) {
            return false;
        }
        Seat seat = seatMapper.selectById(w.getSeatId());
        if (seat == null || seat.getStatus() == null || seat.getStatus() != 1) {
            throw new BizException(ErrorCode.SEAT_NOT_FOUND, "座位已停用，递补终止");
        }

        Slot slot = Slot.of(w.getSlotCode());
        LocalDateTime slotStart = Slot.startAt(w.getReserveDate(), w.getSlotCode());
        LocalDateTime slotEnd = LocalDateTime.of(w.getReserveDate(), slot.getEnd());
        LocalDateTime deadline = slotStart.plusMinutes(checkinGraceMinutes);

        Reservation r = new Reservation();
        r.setUserId(w.getUserId());
        r.setSeatId(w.getSeatId());
        r.setReserveDate(w.getReserveDate());
        r.setSlotCode(slot.name());
        r.setSlotStart(slotStart);
        r.setSlotEnd(slotEnd);
        r.setCheckinDeadline(deadline);
        r.setStatus(0);
        r.setSource(1);     // 标记来源为候补递补，便于统计
        r.setActiveFlag(1);

        try {
            reservationMapper.insert(r); // 若座位已被直接预约，唯一索引在这里拦住
        } catch (DuplicateKeyException e) {
            // 抛出让本事务整体回滚：候补状态回到「排队中」，由外层标记失败
            throw new BizException(ErrorCode.SEAT_OCCUPIED, "座位已被他人抢先预约");
        }

        delayQueueService.addAfterCommit(r.getId(), deadline);
        // 这条候补已经成为预约，超时任务不该再处理它
        delayQueueService.removeWaitlistAfterCommit(waitId);
        log.info("候补递补成功 waitId={} userId={} seatId={} date={} slot={}",
                waitId, w.getUserId(), w.getSeatId(), w.getReserveDate(), w.getSlotCode());
        return true;
    }

    /**
     * 标记候补失败
     * 独立事务：必须在 promoteOne 回滚之后执行，否则状态更新会被一起回滚
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void markFailed(Long waitId, String reason) {
        String r = reason == null ? "未知原因" : reason.substring(0, Math.min(reason.length(), 120));
        waitlistMapper.casFail(waitId, r);
        // 已是终态，超时任务不必再跑
        delayQueueService.removeWaitlistAfterCommit(waitId);
    }
}
