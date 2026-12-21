package com.example.studyroom.service;

import com.example.studyroom.domain.Slot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 基于 Redis ZSet 的延迟队列
 * score = 到期时间戳（毫秒），member = 业务主键
 * 相比 Redis 过期键通知：可精确按 score 范围批量取、可重试、不依赖事件可靠性
 *
 * 同一个类管两条队列：
 *   checkin  未签到释放预约，member = reservation.id
 *   waitlist 候补超时放弃，member = waitlist.id
 * 两者业务含义完全不同，但「入队 / 抢占式出队 / 移除」三件事一模一样。
 * 按 key 参数化而不是复制一份实现，是为了避免两边日后行为分叉。
 */
@Service
public class DelayQueueService {

    private static final Logger log = LoggerFactory.getLogger(DelayQueueService.class);

    private final StringRedisTemplate redis; // Redis 操作入口
    private final String checkinKey;         // 未签到释放队列
    private final String waitlistKey;        // 候补超时放弃队列
    private final int batchSize;             // 单轮最大消费量

    public DelayQueueService(StringRedisTemplate redis,
                             @Value("${app.delay-queue.checkin-key:delay:checkin:unchecked}") String checkinKey,
                             @Value("${app.delay-queue.waitlist-key:delay:waitlist:expire}") String waitlistKey,
                             @Value("${app.delay-queue.batch-size:200}") int batchSize) {
        this.redis = redis;
        this.checkinKey = checkinKey;
        this.waitlistKey = waitlistKey;
        this.batchSize = batchSize;
    }

    // ==================== 签到超时队列（原有用法保持不变） ====================

    /** 立即入队 */
    public void add(Long reservationId, LocalDateTime deadline) {
        push(checkinKey, String.valueOf(reservationId), deadline);
    }

    /** 事务提交后再入队，避免回滚留下指向不存在预约的幽灵任务 */
    public void addAfterCommit(Long reservationId, LocalDateTime deadline) {
        afterCommit(() -> add(reservationId, deadline), "reservationId=" + reservationId);
    }

    /** 出队（取消、签到后调用，避免无谓的到期处理） */
    public void remove(Long reservationId) {
        pop(checkinKey, String.valueOf(reservationId));
    }

    /** 取出所有已到期的预约 id，ZREM 返回值做抢占，多实例不会重复处理 */
    public List<Long> pollDue() {
        return pollDue(checkinKey);
    }

    // ==================== 候补超时队列 ====================

    /** 候补入队：到期时刻 = 时段开始 - 允许排队的最晚时刻 */
    public void addWaitlistAfterCommit(Long waitlistId, LocalDateTime deadline) {
        afterCommit(() -> push(waitlistKey, String.valueOf(waitlistId), deadline),
                "waitlistId=" + waitlistId);
    }

    /** 候补已终结（递补成功/主动退出/递补失败）后出队，避免到期时白跑一趟 */
    public void removeWaitlist(Long waitlistId) {
        pop(waitlistKey, String.valueOf(waitlistId));
    }

    /** 必须在事务提交后移除：事务回滚时这条候补还活着，任务不该丢 */
    public void removeWaitlistAfterCommit(Long waitlistId) {
        afterCommit(() -> removeWaitlist(waitlistId), "waitlistId=" + waitlistId);
    }

    /** 取出所有已到期的候补 id */
    public List<Long> pollDueWaitlist() {
        return pollDue(waitlistKey);
    }

    // ==================== 监控 ====================

    /** 签到队列积压量 */
    public long size() {
        return size(checkinKey);
    }

    /** 候补队列积压量 */
    public long waitlistSize() {
        return size(waitlistKey);
    }

    // ==================== 内部实现：两条队列共用 ====================

    private void push(String key, String member, LocalDateTime deadline) {
        // 必须用业务时区换算：用服务器默认时区的话，部署到 UTC 容器里整个延迟队列会偏 8 小时
        double score = deadline.atZone(Slot.ZONE).toInstant().toEpochMilli();
        redis.opsForZSet().add(key, member, score);
    }

    private void pop(String key, String member) {
        redis.opsForZSet().remove(key, member);
    }

    /**
     * 取出已到期成员
     * 用 ZREM 的返回值做抢占：只有真正删掉 member 的那台实例才获得处理权
     */
    private List<Long> pollDue(String key) {
        long now = System.currentTimeMillis();
        Set<String> members = redis.opsForZSet()
                .rangeByScore(key, 0, now, 0, batchSize); // 按 score 范围取到期成员
        if (members == null || members.isEmpty()) {
            return List.of();
        }
        List<Long> owned = new ArrayList<>(members.size());
        for (String member : members) {
            Long removed = redis.opsForZSet().remove(key, member); // 原子删除
            if (removed != null && removed > 0) {
                try {
                    owned.add(Long.valueOf(member));
                } catch (NumberFormatException e) {
                    log.warn("延迟队列 {} 存在非法成员，已丢弃: {}", key, member);
                }
            }
        }
        return owned;
    }

    private long size(String key) {
        Long size = redis.opsForZSet().zCard(key);
        return size == null ? 0L : size;
    }

    /**
     * 事务提交后执行
     * 若在事务内直接写 Redis，事务回滚后会留下"幽灵任务"，指向一条不存在的记录
     */
    private void afterCommit(Runnable action, String tag) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        action.run();
                    } catch (Exception e) {
                        log.error("延迟队列操作失败，将由兜底扫描补处理，{}", tag, e);
                    }
                }
            });
        } else {
            action.run();
        }
    }
}
