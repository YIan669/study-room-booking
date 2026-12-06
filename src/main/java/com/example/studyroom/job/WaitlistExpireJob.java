package com.example.studyroom.job;

import com.example.studyroom.entity.Waitlist;
import com.example.studyroom.mapper.WaitlistMapper;
import com.example.studyroom.service.DelayQueueService;
import com.example.studyroom.service.WaitlistService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 候补超时自动放弃任务
 * 与未签到释放同一套结构，两条链路：
 *   1. 主链路：Redis ZSet 延迟队列 delay:waitlist:expire，1 秒轮询
 *   2. 兜底链路：每分钟扫一次仍在排队的记录，弥补 Redis 丢数据、服务宕机期间的漏处理
 *
 * 为什么要做这件事（不只是"清理队列"）：
 *   没有过期机制时，一个早已开始的时段仍会触发递补，生成 checkin_deadline 已过的预约，
 *   延迟队列下一秒把它判超时释放，释放又触发下一位递补 —— 整条队列连环空转，
 *   每个用户都收到一条"递补成功"然后又立刻被释放，实际谁也没拿到座位。
 */
@Component
public class WaitlistExpireJob {

    private static final Logger log = LoggerFactory.getLogger(WaitlistExpireJob.class);

    /** 兜底扫描单次处理上限：排队记录天然很少，200 条足够一次扫完 */
    private static final int FALLBACK_LIMIT = 200;

    private final DelayQueueService delayQueueService;
    private final WaitlistService waitlistService;
    private final WaitlistMapper waitlistMapper;

    public WaitlistExpireJob(DelayQueueService delayQueueService,
                             WaitlistService waitlistService,
                             WaitlistMapper waitlistMapper) {
        this.delayQueueService = delayQueueService;
        this.waitlistService = waitlistService;
        this.waitlistMapper = waitlistMapper;
    }

    /** 主链路：pollDueWaitlist 内部用 ZREM 抢占，多实例部署不会重复处理 */
    @Scheduled(fixedDelayString = "${app.delay-queue.poll-interval-ms:1000}")
    public void consumeDelayQueue() {
        List<Long> dueIds = delayQueueService.pollDueWaitlist();
        for (Long id : dueIds) {
            try {
                waitlistService.expireIfDue(id); // CAS 幂等，重复消费无副作用
            } catch (Exception e) {
                log.error("候补超时处理失败 waitId={}", id, e);
            }
        }
    }

    /** 兜底链路：DB 才是事实来源 */
    @Scheduled(fixedDelay = 60_000L)
    public void fallbackScan() {
        List<Waitlist> queuing = waitlistMapper.selectQueuing(FALLBACK_LIMIT);
        int expired = 0;
        for (Waitlist w : queuing) {
            try {
                // 传对象而不是 id，省掉这里逐条回查一次数据库
                if (waitlistService.expireIfDue(w)) {
                    expired++;
                }
            } catch (Exception e) {
                log.error("兜底扫描处理候补超时失败 waitId={}", w.getId(), e);
            }
        }
        if (expired > 0) {
            log.warn("兜底扫描到 {} 条到期候补，已全部标记超时放弃", expired);
        }
    }
}
