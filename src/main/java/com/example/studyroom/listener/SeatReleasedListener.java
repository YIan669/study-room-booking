package com.example.studyroom.listener;

import com.example.studyroom.config.AsyncConfig;
import com.example.studyroom.event.SeatReleasedEvent;
import com.example.studyroom.service.WaitlistService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 座位释放监听器
 * AFTER_COMMIT 保证：座位释放的事务已提交后才开始递补，
 * 否则递补读到的是旧状态，可能出现「座位明明被释放却插入失败」。
 *
 * @Async 保证：递补不占用取消请求的线程。
 * 之前是同步执行的，候补队列有 20 个人时，用户点「取消」要等这 20 次独立事务跑完才收到响应。
 * 异步之后代价是「进程被 kill 时队列里的递补任务会丢」，靠下一次座位释放或人工补偿修复。
 */
@Component
public class SeatReleasedListener {

    private static final Logger log = LoggerFactory.getLogger(SeatReleasedListener.class);

    private final WaitlistService waitlistService;

    public SeatReleasedListener(WaitlistService waitlistService) {
        this.waitlistService = waitlistService;
    }

    @Async(AsyncConfig.SEAT_RELEASED_EXECUTOR)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onSeatReleased(SeatReleasedEvent event) {
        try {
            waitlistService.promote(event.getSeatId(), event.getReserveDate(), event.getSlotCode());
        } catch (Exception e) {
            // 递补失败不影响已经完成的释放，靠运维补偿或下次释放继续
            log.error("座位释放后递补异常 seatId={} date={} slot={}",
                    event.getSeatId(), event.getReserveDate(), event.getSlotCode(), e);
        }
    }
}
