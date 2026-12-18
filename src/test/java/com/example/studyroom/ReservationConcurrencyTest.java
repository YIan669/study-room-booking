package com.example.studyroom;

import com.example.studyroom.common.BizException;
import com.example.studyroom.common.ErrorCode;
import com.example.studyroom.domain.Slot;
import com.example.studyroom.dto.SlotRequest;
import com.example.studyroom.entity.Seat;
import com.example.studyroom.entity.User;
import com.example.studyroom.mapper.SeatMapper;
import com.example.studyroom.mapper.UserMapper;
import com.example.studyroom.service.ReservationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 并发抢座：同一座位、同一时段、6 个不同用户同时下单。
 * 正确性不靠应用层加锁，而靠数据库唯一索引 uk_seat_date_slot_flag。
 * 期望：每轮恰好 1 个成功，其余 5 个收到 40901，且数据库只有 1 条有效预约。
 * 没有 Docker 且未设置 IT_EXTERNAL 时整类跳过（JUnit 的条件注解不会被继承，所以这里要再标一次）。
 */
@EnabledIf("com.example.studyroom.DockerSupport#isTestEnvironmentReady")
class ReservationConcurrencyTest extends IntegrationTestBase {

    private static final int THREADS = 6;
    private static final int ROUNDS = 3;
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    @Autowired
    private ReservationService reservationService;

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private SeatMapper seatMapper;

    @Test
    void onlyOneOfSixConcurrentRequestsWins() throws Exception {
        List<Long> userIds = userMapper.selectList(null).stream()
                .map(User::getId)
                .sorted()
                .toList();
        List<Long> seatIds = seatMapper.selectList(null).stream()
                .map(Seat::getId)
                .sorted()
                .limit(ROUNDS)
                .toList();
        assertEquals(THREADS, userIds.size(), "用例依赖 DataInitializer 初始化的 6 个账号");
        assertEquals(ROUNDS, seatIds.size());

        for (int round = 0; round < ROUNDS; round++) {
            Long seatId = seatIds.get(round);
            LocalDate date = LocalDate.now(ZONE).plusDays(round + 1L);

            SlotRequest request = new SlotRequest();
            request.setSeatId(seatId);
            request.setReserveDate(date);
            request.setSlotCode(Slot.MORNING.name());

            List<Attempt> results = race(userIds, request);

            results.forEach(a -> assertNull(a.failure, () -> "出现非业务异常：" + a.failure));
            long success = results.stream().filter(a -> a.error == null).count();
            long seatOccupied = results.stream()
                    .filter(a -> a.error == ErrorCode.SEAT_OCCUPIED)
                    .count();
            assertEquals(1, success, "第 " + round + " 轮应只有 1 个成功：" + results);
            assertEquals(THREADS - 1, seatOccupied,
                    "其余请求应全部是座位冲突 40901：" + results);

            Integer activeRows = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM reservation " +
                            "WHERE seat_id = ? AND reserve_date = ? AND slot_code = ? AND active_flag = 1",
                    Integer.class, seatId, date, Slot.MORNING.name());
            assertEquals(1, activeRows, "数据库中该座位该时段只能存在 1 条有效预约");
        }
    }

    /**
     * 用 CountDownLatch 让 6 个线程尽可能同时发起请求，
     * 而不是在测试线程里串行调用。
     */
    private List<Attempt> race(List<Long> userIds, SlotRequest request) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        CountDownLatch ready = new CountDownLatch(THREADS);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Attempt>> futures = new ArrayList<>();
        try {
            for (Long userId : userIds) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    try {
                        reservationService.create(userId, request);
                        return Attempt.success();
                    } catch (BizException e) {
                        return Attempt.bizFailure(e.getErrorCode());
                    } catch (Throwable t) {
                        return Attempt.unexpected(t);
                    }
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS), "线程未能在 5 秒内全部就绪");
            start.countDown();

            List<Attempt> results = new ArrayList<>(futures.size());
            for (Future<Attempt> future : futures) {
                results.add(future.get(15, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    /** 单个线程的结果：成功 / 业务失败（带错误码）/ 非业务异常 */
    private static final class Attempt {

        private final ErrorCode error;
        private final Throwable failure;

        private Attempt(ErrorCode error, Throwable failure) {
            this.error = error;
            this.failure = failure;
        }

        static Attempt success() {
            return new Attempt(null, null);
        }

        static Attempt bizFailure(ErrorCode error) {
            return new Attempt(error, null);
        }

        static Attempt unexpected(Throwable failure) {
            return new Attempt(null, failure);
        }

        @Override
        public String toString() {
            return failure != null ? "unexpected:" + failure : String.valueOf(error);
        }
    }
}
