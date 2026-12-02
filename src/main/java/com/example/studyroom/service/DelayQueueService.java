package com.example.studyroom.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 基于 Redis ZSet 的延迟队列
 * score = 到期时间戳（毫秒），member = 预约 id
 * 相比 Redis 过期键通知：可精确按 score 范围批量取、可重试、不依赖事件可靠性
 */
@Service
public class DelayQueueService {

    private static final Logger log = LoggerFactory.getLogger(DelayQueueService.class);

    private final StringRedisTemplate redis; // Redis 操作入口
    private final String checkinKey;         // 未签到释放队列的 key
    private final int batchSize;             // 单轮最大消费量

    public DelayQueueService(StringRedisTemplate redis,
                             @Value("${app.delay-queue.checkin-key:delay:checkin:unchecked}") String checkinKey,
                             @Value("${app.delay-queue.batch-size:200}") int batchSize) {
        this.redis = redis;
        this.checkinKey = checkinKey;
        this.batchSize = batchSize;
    }

    /** 立即入队 */
    public void add(Long reservationId, LocalDateTime deadline) {
        double score = deadline.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        redis.opsForZSet().add(checkinKey, String.valueOf(reservationId), score);
    }

    /**
     * 事务提交后再入队
     * 若在事务内直接写 Redis，事务回滚后会留下"幽灵到期任务"，指向一条不存在的预约
     */
    public void addAfterCommit(Long reservationId, LocalDateTime deadline) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        add(reservationId, deadline);
                    } catch (Exception e) {
                        log.error("延迟队列入队失败，将由兜底扫描补处理，reservationId={}", reservationId, e);
                    }
                }
            });
        } else {
            add(reservationId, deadline);
        }
    }

    /** 出队（取消、签到后调用，避免无谓的到期处理） */
    public void remove(Long reservationId) {
        redis.opsForZSet().remove(checkinKey, String.valueOf(reservationId));
    }

    /**
     * 取出所有已到期的预约 id
     * 用 ZREM 的返回值做抢占：只有真正删掉 member 的那台实例才获得处理权，
     * 多实例部署时不会重复处理同一条预约。
     */
    public List<Long> pollDue() {
        long now = System.currentTimeMillis();
        Set<String> members = redis.opsForZSet()
                .rangeByScore(checkinKey, 0, now, 0, batchSize); // 按 score 范围取到期成员
        if (members == null || members.isEmpty()) {
            return List.of();
        }
        List<Long> owned = new ArrayList<>(members.size());
        for (String member : members) {
            Long removed = redis.opsForZSet().remove(checkinKey, member); // 原子删除
            if (removed != null && removed > 0) {
                try {
                    owned.add(Long.valueOf(member));
                } catch (NumberFormatException e) {
                    log.warn("延迟队列存在非法成员，已丢弃: {}", member);
                }
            }
        }
        return owned;
    }

    /** 当前队列积压量，用于监控 */
    public long size() {
        Long size = redis.opsForZSet().zCard(checkinKey);
        return size == null ? 0L : size;
    }
}
