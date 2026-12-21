package com.example.studyroom.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ThreadPoolExecutor;

/**
 * 异步执行配置
 * 目前只有一处异步：座位释放后的候补递补。
 * 它原来是同步跑在取消请求的线程里的 —— 候补队列长的时候，
 * 用户点「取消」要等最多 20 个候选人各开一次独立事务才拿到响应。
 */
@Configuration
@EnableAsync
public class AsyncConfig {

    /** 座位释放事件专用线程池名，@Async 里按名字引用 */
    public static final String SEAT_RELEASED_EXECUTOR = "seatReleasedExecutor";

    /**
     * 递补线程池
     * 用 ThreadPoolTaskExecutor 显式配置，而不是 Executors.newXxxThreadPool()：
     * 后者用无界队列，任务堆积时只会把内存撑爆，且线程名不可读。
     * 队列满时走 CallerRunsPolicy —— 宁可让提交线程自己跑（退化成同步），也不丢任务。
     */
    @Bean(SEAT_RELEASED_EXECUTOR)
    public ThreadPoolTaskExecutor seatReleasedExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(500);
        executor.setThreadNamePrefix("seat-released-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        // 停机时把队列里的递补跑完再退出，避免座位释放了却没人递补
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(10);
        executor.initialize();
        return executor;
    }
}
