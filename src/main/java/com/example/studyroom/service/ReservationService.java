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
    private final DelayQueueService delayQueueService;
    private final ApplicationEventPublisher eventPublisher;
    private final int checkinGraceMinutes; // 签到宽限分钟数

    public ReservationService(ReservationMapper reservationMapper,
                              SeatMapper seatMapper,
                              DelayQueueService delayQueueService,
                              ApplicationEventPublisher eventPublisher,
                              @Value("${app.booking.checkin-grace-minutes:15}") int checkinGraceMinutes) {
        this.reservationMapper = reservationMapper;
        this.seatMapper = seatMapper;
        this.delayQueueService = delayQueueService;
        this.eventPublisher = eventPublisher;
        this.checkinGraceMinutes = checkinGraceMinutes;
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
        LocalDateTime slotStart = LocalDateTime.of(date, slot.getStart());  // 时段开始
        LocalDateTime slotEnd = LocalDateTime.of(date, slot.getEnd());      // 时段结束
        // 时段已经开始的不允许再约，否则进来就是一条“入队即到期”的无效预约
        if (slotStart.isBefore(LocalDateTime.now())) {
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
     */
    @Transactional(rollbackFor = Exception.class)
    public void cancel(Long userId, Long reservationId) {
        int rows = reservationMapper.casCancel(reservationId, userId);
        if (rows != 1) {
            // 影响行数为 0 时区分「不存在」与「状态不允许」
            Reservation exist = reservationMapper.selectById(reservationId);
            if (exist == null || !exist.getUserId().equals(userId)) {
                throw new BizException(ErrorCode.RESERVATION_NOT_FOUND);
            }
            throw new BizException(ErrorCode.RESERVATION_STATE_ERROR, "该预约已取消或已过期");
        }
        delayQueueService.remove(reservationId); // 立即出队，避免无谓的到期处理
        Reservation r = reservationMapper.selectById(reservationId);
        // 事务提交后才触发递补，确保释放已落库
        eventPublisher.publishEvent(new SeatReleasedEvent(r.getSeatId(), r.getReserveDate(), r.getSlotCode()));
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
