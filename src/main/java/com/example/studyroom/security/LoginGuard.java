package com.example.studyroom.security;

import com.example.studyroom.common.BizException;
import com.example.studyroom.common.ErrorCode;
import com.example.studyroom.common.RedisKeys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.stereotype.Component;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * 登录防爆破
 *
 * 为什么用 ZSet 而不是 INCR：
 *   INCR 是固定窗口——第 10 分钟错 4 次，第 16 分钟错 1 次仍算 5 次，会被莫名锁住。
 *   ZSet 每个成员带时间戳（score），每次判定前先剔除滑出窗口的成员，
 *   数出来的永远是「最近 N 分钟内」的真实失败次数。
 *
 * 为什么成功要删两个 key：
 *   失败计数和锁是两套状态，任何一套残留都会让「登录成功」变得没有意义。
 *
 * 为什么所有 Redis 操作都 try/catch 后放行（fail-open）：
 *   登录是核心链路，Redis 抖动不该让全站登不进去。降级期间防爆破失效，
 *   但记 ERROR 日志，运维能从日志里看见。
 */
@Component
public class LoginGuard {

    private static final Logger log = LoggerFactory.getLogger(LoginGuard.class);

    private final StringRedisTemplate redis;
    private final int maxFailures;     // 窗口内允许的最大失败次数
    private final long windowMillis;   // 滑动窗口长度（毫秒）
    private final long lockMillis;     // 锁定持续时长（毫秒）

    public LoginGuard(StringRedisTemplate redis,
                      @Value("${app.auth.login-max-failures:5}") int maxFailures,
                      @Value("${app.auth.login-window-minutes:15}") long windowMinutes,
                      @Value("${app.auth.login-lock-minutes:15}") long lockMinutes) {
        this.redis = redis;
        this.maxFailures = maxFailures;
        this.windowMillis = TimeUnit.MINUTES.toMillis(windowMinutes);
        this.lockMillis = TimeUnit.MINUTES.toMillis(lockMinutes);
    }

    /**
     * 登录前先过这一关：仍在锁定中就抛 40104，不再查库、不再跑 BCrypt。
     * 省下的不只是数据库查询——BCrypt 单次上百毫秒，锁定期间拒绝它才是真的省 CPU。
     */
    public void assertNotLocked(String username) {
        long remainSeconds;
        try {
            Long ttl = redis.getExpire(RedisKeys.loginLock(username), TimeUnit.SECONDS);
            // getExpire 返回 -2 表示 key 不存在、-1 表示无过期时间、0 表示不足 1 秒
            if (ttl == null || ttl <= 0) {
                return;
            }
            remainSeconds = ttl;
        } catch (Exception e) {
            log.error("登录锁定检查失败，降级放行 username={}", username, e);
            return;
        }
        // 向上取整：剩 30 秒时说「1 分钟」比说「0 分钟」更像人话
        long minutes = (remainSeconds + 59) / 60;
        throw new BizException(ErrorCode.LOGIN_LOCKED,
                "登录失败次数过多，账号已锁定，请 " + minutes + " 分钟后重试");
    }

    /**
     * 记录一次失败。
     * 达到阈值立刻上锁，并把失败窗口清空 —— 否则锁一到期，历史失败还在窗口里，
     * 用户再错一次就立刻被二次锁定，等于锁了 30 分钟。
     */
    public void recordFailure(String username) {
        String failKey = RedisKeys.loginFail(username);
        String lockKey = RedisKeys.loginLock(username);
        try {
            long now = System.currentTimeMillis();
            ZSetOperations<String, String> zset = redis.opsForZSet();

            // ① 剔除滑出窗口的旧失败，保证计数只反映「最近 windowMillis」
            zset.removeRangeByScore(failKey, 0, now - windowMillis);
            // ② 记一次失败。member 必须带随机串，否则同一毫秒内的多次失败会被合并成一条
            zset.add(failKey, now + ":" + UUID.randomUUID(), now);
            // ③ 窗口 key 自带过期，没人再来时不会留下永久垃圾
            redis.expire(failKey, windowMillis, TimeUnit.MILLISECONDS);

            // ④ 达到阈值：上锁 + 清空窗口
            Long count = zset.zCard(failKey);
            if (count != null && count >= maxFailures) {
                redis.opsForValue().set(lockKey, String.valueOf(now), lockMillis, TimeUnit.MILLISECONDS);
                redis.delete(failKey);
                log.warn("登录失败达 {} 次，账号锁定 {} 分钟 username={}",
                        maxFailures, TimeUnit.MILLISECONDS.toMinutes(lockMillis), username);
            }
        } catch (Exception e) {
            log.error("登录失败计数写入失败，降级为不计数 username={}", username, e);
        }
    }

    /** 登录成功：窗口与锁一起清空，计数从 0 开始 */
    public void recordSuccess(String username) {
        try {
            redis.delete(RedisKeys.loginFail(username));
            redis.delete(RedisKeys.loginLock(username));
        } catch (Exception e) {
            log.error("登录成功清空失败计数出错 username={}", username, e);
        }
    }
}
