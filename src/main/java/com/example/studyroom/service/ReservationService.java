package com.example.studyroom.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.studyroom.common.BizException;
import com.example.studyroom.common.ErrorCode;
import com.example.studyroom.domain.Slot;
import com.example.studyroom.dto.SlotRequest;
import com.example.studyroom.entity.Reservation;
import com.example.studyroom.entity.Seat;
import com.example.studyroom.event.SeatReleasedEvent;
import com.example.studyroom.mapper.ReservationMapper;
import com.example.studyroom.mapper.SeatMapper;
import com.example.studyroom.mapper.UserMapper;
import com.example.studyroom.vo.ReservationView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 预约服务
 * 并发核心：不做「先查后插」，直接 INSERT，让唯一索引判定冲突
 */
@Service
public class ReservationService {

    private static final Logger log = LoggerFactory.getLogger(ReservationService.class);

    private final ReservationMapper reservationMapper;
    private final SeatMapper seatMapper;
    private final UserMapper userMapper;
    private final DelayQueueService delayQueueService;
    private final ApplicationEventPublisher eventPublisher;
    private final int checkinGraceMinutes;  // 签到宽限分钟数
    private final int cancelLimitPerMonth;  // 每个用户自然月内最多取消次数
    private final int cancelWindowMinutes;  // 距时段开始不足该分钟数时禁止取消
    private final int maxAdvanceDays;       // 最多可提前预约的天数

    public ReservationService(ReservationMapper reservationMapper,
                              SeatMapper seatMapper,
                              UserMapper userMapper,
                              DelayQueueService delayQueueService,
                              ApplicationEventPublisher eventPublisher,
                              @Value("${app.booking.checkin-grace-minutes:15}") int checkinGraceMinutes,
                              @Value("${app.booking.cancel-limit-per-month:3}") int cancelLimitPerMonth,
                              @Value("${app.booking.cancel-window-minutes:15}") int cancelWindowMinutes,
                              @Value("${app.booking.max-advance-days:30}") int maxAdvanceDays) {
        this.reservationMapper = reservationMapper;
        this.seatMapper = seatMapper;
        this.userMapper = userMapper;
        this.delayQueueService = delayQueueService;
        this.eventPublisher = eventPublisher;
        this.checkinGraceMinutes = checkinGraceMinutes;
        this.cancelLimitPerMonth = cancelLimitPerMonth;
        this.cancelWindowMinutes = cancelWindowMinutes;
        this.maxAdvanceDays = maxAdvanceDays;
    }

    /**
     * 创建预约
     * 1. 软校验座位是否存在、是否可用（只为给出友好提示，不承担并发正确性）
     * 2. 直接 INSERT，冲突由唯一索引抛出
     * 3. 事务提交后再写入延迟队列
     */
    @Transactional(rollbackFor = Exception.class)
    public ReservationView create(Long userId, SlotRequest req) {
        Slot slot = Slot.of(req.getSlotCode());                       // 校验并解析时段
        Seat seat = seatMapper.selectById(req.getSeatId());           // 座位存在性
        if (seat == null || seat.getStatus() == null || seat.getStatus() != 1) {
            throw new BizException(ErrorCode.SEAT_NOT_FOUND);
        }

        LocalDate date = req.getReserveDate();
        // 上限约束：没有它，一个人可以把未来任意日期的整间自习室都占掉
        if (date.isAfter(LocalDate.now(Slot.ZONE).plusDays(maxAdvanceDays))) {
            throw new BizException(ErrorCode.DATE_ILLEGAL,
                    "最多只能预约 " + maxAdvanceDays + " 天内的座位");
        }
        LocalDateTime slotStart = LocalDateTime.of(date, slot.getStart());  // 时段开始
        LocalDateTime slotEnd = LocalDateTime.of(date, slot.getEnd());      // 时段结束
        // 时段已经开始的不允许再约，否则进来就是一条“入队即到期”的无效预约
        if (slotStart.isBefore(LocalDateTime.now(Slot.ZONE))) {
            throw new BizException(ErrorCode.PARAM_ERROR, "该时段已开始，无法预约");
        }
        LocalDateTime deadline = slotStart.plusMinutes(checkinGraceMinutes); // 签到截止

        Reservation r = new Reservation();
        r.setUserId(userId);
        r.setSeatId(seat.getId());
        r.setReserveDate(date);
        r.setSlotCode(slot.name());
        r.setSlotStart(slotStart);
        r.setSlotEnd(slotEnd);
        r.setCheckinDeadline(deadline);
        r.setStatus(0);       // 待签到
        r.setSource(0);       // 自主预约
        r.setActiveFlag(1);   // 占用中，参与唯一索引

        try {
            reservationMapper.insert(r); // 唯一索引 (seat,date,slot,active) 在此刻判定成败
        } catch (DuplicateKeyException e) {
            throw translateDuplicate(e); // 转成明确业务错误，不把 500 抛给前端
        }

        // 事务提交后再入延迟队列，避免回滚留下幽灵任务
        delayQueueService.addAfterCommit(r.getId(), deadline);
        return toView(r, seat);
    }

    /**
     * 取消预约：CAS 更新，成功后发布座位释放事件
     *
     * 校验顺序有讲究：锁用户行 -> 取预约 -> 时间窗 -> 配额 -> CAS
     * 后半段两项校验都依赖预约本体，所以必须在锁之后读，不能为了"省一次查询"提前读。
     */
    @Transactional(rollbackFor = Exception.class)
    public void cancel(Long userId, Long reservationId) {
        // ① 本事务第一条 SQL：锁用户行。锁定读是当前读、不建立快照，
        //    后续 COUNT 才能读到其他事务刚提交的取消，避免两个请求都放行
        userMapper.lockById(userId);

        // ② 取预约本体。必须在锁之后：若在 FOR UPDATE 之前出现一致性读，
        //    快照会提前建立，后面的 COUNT 就会读到旧数据，配额被突破
        Reservation target = reservationMapper.selectById(reservationId);
        if (target == null || !target.getUserId().equals(userId)) {
            throw new BizException(ErrorCode.RESERVATION_NOT_FOUND);
        }
        if (target.getStatus() != 0 && target.getStatus() != 1) {
            throw new BizException(ErrorCode.RESERVATION_STATE_ERROR, "该预约已取消或已过期");
        }

        // ③ 时间窗：只约束「尚未签到」的预约
        //    已签到意味着时段已开始，此刻距开课必然不足 N 分钟，
        //    若一并拦截会把「签到后退座」这个已有能力隐性废掉
        //    边界：恰好等于 N 分钟时拒绝（now 不早于截止点即拒绝）
        if (target.getStatus() == 0) {
            LocalDateTime cancelDeadline = target.getSlotStart().minusMinutes(cancelWindowMinutes);
            if (!LocalDateTime.now(Slot.ZONE).isBefore(cancelDeadline)) {
                throw new BizException(ErrorCode.CANCEL_WINDOW_CLOSED,
                        "距开课不足 " + cancelWindowMinutes + " 分钟，无法取消");
            }
        }

        // ④ 自然月配额：每月 1 日 0 点清零，口径为「取消动作发生的月份」
        LocalDateTime monthStart = LocalDate.now(Slot.ZONE).withDayOfMonth(1).atStartOfDay();
        int used = reservationMapper.countCancelled(userId, monthStart, monthStart.plusMonths(1));
        if (used >= cancelLimitPerMonth) {
            throw new BizException(ErrorCode.CANCEL_QUOTA_EXCEEDED,
                    "本月最多取消 " + cancelLimitPerMonth + " 次，已用 " + used + " 次");
        }

        // ⑤ CAS 取消，成功后写入 cancel_time；配额从明细派生，不单独存计数
        int rows = reservationMapper.casCancel(reservationId, userId, LocalDateTime.now(Slot.ZONE));
        if (rows != 1) {
            // 前面已校验状态，走到这里说明并发下状态刚被别的事务改掉
            throw new BizException(ErrorCode.RESERVATION_STATE_ERROR, "该预约已取消或已过期");
        }
        delayQueueService.remove(reservationId); // 立即出队，避免无谓的到期处理
        Reservation r = reservationMapper.selectById(reservationId);
        // 事务提交后才触发递补，确保释放已落库
        eventPublisher.publishEvent(new SeatReleasedEvent(r.getSeatId(), r.getReserveDate(), r.getSlotCode()));
    }

    /**
     * 管理员强制取消：不受用户侧的时间窗与月度配额约束
     * 但「释放座位」的后续动作必须和用户取消完全一致：
     * 出延迟队列 + 发布座位释放事件，否则候补永远不会被递补上来，
     * 而且 cancel_by 记 1，月度配额统计不会把这笔账算到用户头上
     */
    @Transactional(rollbackFor = Exception.class)
    public void adminCancel(Long reservationId) {
        Reservation target = reservationMapper.selectById(reservationId);
        if (target == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "预约不存在");
        }
        if (target.getActiveFlag() == null || target.getActiveFlag() != 1) {
            throw new BizException(ErrorCode.RESERVATION_STATE_ERROR, "该预约已终结");
        }
        // CAS：并发下可能已被用户自己取消或超时释放，只有改到 1 行才算成功
        int rows = reservationMapper.casAdminCancel(reservationId, LocalDateTime.now(Slot.ZONE));
        if (rows != 1) {
            throw new BizException(ErrorCode.RESERVATION_STATE_ERROR, "该预约已终结");
        }
        delayQueueService.remove(reservationId);
        // 座位信息不随取消变化，直接用取消前读到的值
        eventPublisher.publishEvent(
                new SeatReleasedEvent(target.getSeatId(), target.getReserveDate(), target.getSlotCode()));
    }

    /** 签到：只对待签到记录生效 */
    @Transactional(rollbackFor = Exception.class)
    public void checkin(Long userId, Long reservationId) {
        int rows = reservationMapper.casCheckin(reservationId, userId);
        if (rows != 1) {
            throw new BizException(ErrorCode.RESERVATION_STATE_ERROR, "预约不存在或已不是待签到状态");
        }
        delayQueueService.remove(reservationId); // 已签到，不再需要超时释放
    }

    /**
     * 超时释放：由延迟队列或兜底扫描触发
     * CAS 只有一次能成功，重复消费不会重复释放
     * @return true 表示本次真正执行了释放
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean expireAndRelease(Long reservationId) {
        int rows = reservationMapper.casExpire(reservationId);
        if (rows != 1) {
            return false; // 已签到/已取消/已被别的实例处理
        }
        Reservation r = reservationMapper.selectById(reservationId);
        log.info("预约超时释放 reservationId={} seatId={} date={} slot={}",
                reservationId, r.getSeatId(), r.getReserveDate(), r.getSlotCode());
        eventPublisher.publishEvent(new SeatReleasedEvent(r.getSeatId(), r.getReserveDate(), r.getSlotCode()));
        return true;
    }

    /** 我的预约列表 */
    public List<ReservationView> listMine(Long userId, LocalDate date) {
        List<Reservation> list = reservationMapper.selectList(
                Wrappers.<Reservation>lambdaQuery()
                        .eq(Reservation::getUserId, userId)
                        .eq(date != null, Reservation::getReserveDate, date)
                        .orderByDesc(Reservation::getReserveDate)
                        .orderByDesc(Reservation::getId));
        if (list.isEmpty()) {
            return Collections.emptyList();
        }
        // 一次性把座位信息捞回来，避免逐条查询造成 N+1
        List<Long> seatIds = list.stream().map(Reservation::getSeatId).distinct().toList();
        Map<Long, Seat> seatMap = seatMapper.selectBatchIds(seatIds).stream()
                .collect(Collectors.toMap(Seat::getId, Function.identity()));
        return list.stream().map(r -> toView(r, seatMap.get(r.getSeatId()))).toList();
    }

    /**
     * 唯一索引冲突翻译
     * 两条唯一索引要区分开：一个是座位被抢，一个是自己重复占坑
     */
    private BizException translateDuplicate(DuplicateKeyException e) {
        String msg = String.valueOf(e.getMostSpecificCause().getMessage());
        if (msg.contains("uk_user_date_slot_flag")) {
            return new BizException(ErrorCode.SLOT_CONFLICT);
        }
        return new BizException(ErrorCode.SEAT_OCCUPIED);
    }

    /** 实体转视图 */
    private ReservationView toView(Reservation r, Seat seat) {
        ReservationView v = new ReservationView();
        v.setId(r.getId());
        v.setSeatId(r.getSeatId());
        v.setReserveDate(r.getReserveDate());
        v.setSlotCode(r.getSlotCode());
        v.setSlotStart(r.getSlotStart());
        v.setSlotEnd(r.getSlotEnd());
        v.setCheckinDeadline(r.getCheckinDeadline());
        v.setStatus(r.getStatus());
        v.setSource(r.getSource());
        if (seat != null) {
            v.setRoomNo(seat.getRoomNo());
            v.setSeatNo(seat.getSeatNo());
        }
        return v;
    }
}
