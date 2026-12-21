package com.example.studyroom.job;

import com.example.studyroom.domain.Slot;
import com.example.studyroom.entity.Reservation;
import com.example.studyroom.mapper.ReservationMapper;
import com.example.studyroom.service.DelayQueueService;
import com.example.studyroom.service.ReservationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 未签到预约的超时释放任务
 * 两条链路：
 *   1. 主链路：Redis ZSet 延迟队列，1 秒轮询，精度取决于轮询间隔
 *   2. 兜底链路：每分钟扫一次 DB，弥补 Redis 丢数据、服务宕机期间的漏处理
 */
@Component
public class ReservationExpireJob {

    private static final Logger log = LoggerFactory.getLogger(ReservationExpireJob.class);

    /** 兜底扫描单次处理上限，避免一次性打满数据库 */
    private static final int FALLBACK_LIMIT = 100;

    private final DelayQueueService delayQueueService;
    private final ReservationService reservationService;
    private final ReservationMapper reservationMapper;

    public ReservationExpireJob(DelayQueueService delayQueueService,
                                ReservationService reservationService,
                                ReservationMapper reservationMapper) {
        this.delayQueueService = delayQueueService;
        this.reservationService = reservationService;
        this.reservationMapper = reservationMapper;
    }

    /**
     * 主链路：消费到期预约
     * fixedDelay 保证上一轮跑完才排下一轮，不会堆积任务
     */
    @Scheduled(fixedDelayString = "${app.delay-queue.poll-interval-ms:1000}")
    public void consumeDelayQueue() {
        List<Long> dueIds = delayQueueService.pollDue(); // 内部用 ZREM 抢占，多实例安全
        for (Long id : dueIds) {
            try {
                reservationService.expireAndRelease(id); // CAS 幂等，重复消费无副作用
            } catch (Exception e) {
                log.error("超时释放失败 reservationId={}", id, e);
            }
        }
    }

    /** 兜底链路：DB 才是事实来源 */
    @Scheduled(fixedDelay = 60_000L)
    public void fallbackScan() {
        List<Reservation> expired = reservationMapper.selectExpired(
                LocalDateTime.now(Slot.ZONE), FALLBACK_LIMIT);
        if (expired.isEmpty()) {
            return;
        }
        log.warn("兜底扫描到 {} 条超时未签到预约", expired.size());
        for (Reservation r : expired) {
            try {
                reservationService.expireAndRelease(r.getId());
            } catch (Exception e) {
                log.error("兜底释放失败 reservationId={}", r.getId(), e);
            }
        }
    }
}
