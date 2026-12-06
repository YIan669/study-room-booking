package com.example.studyroom;

import org.testcontainers.DockerClientFactory;

/**
 * Docker 可用性探测，供集成测试决定「运行」还是「跳过」。
 *
 * 为什么需要它：Testcontainers 连不上 Docker 时会在静态初始化阶段直接抛异常，
 * 表现为整个构建失败。对 clone 下来只想跑一下的人（以及 CI 里没有 Docker 的场景），
 * 这会把「一个用例跑不了」放大成「项目构建不通过」。所以必须先探测、再决定跳过。
 */
public final class DockerSupport {

    /** 探测结果缓存：容器探测要花几百毫秒到数秒，每个测试类都探一次不值得 */
    private static volatile Boolean available;

    private DockerSupport() {
    }

    /**
     * 测试环境是否就绪：显式指定了外部 MySQL/Redis（IT_EXTERNAL=true），或本机 Docker 可用。
     * JUnit 的 @EnabledIf 直接引用本方法，返回 false 时整个测试类被跳过而非失败。
     */
    public static boolean isTestEnvironmentReady() {
        if ("true".equalsIgnoreCase(System.getenv("IT_EXTERNAL"))) {
            return true;
        }
        return isAvailable();
    }

    /** 本机 Docker 是否可用（结果缓存，探测失败按不可用处理，不抛出） */
    public static boolean isAvailable() {
        if (available == null) {
            synchronized (DockerSupport.class) {
                if (available == null) {
                    available = probe();
                }
            }
        }
        return available;
    }

    private static boolean probe() {
        try {
            // docker-java 默认按 API 1.32 发请求，而新版 Docker Engine（29+）的最低支持版本已提到 1.40，
            // 请求会被直接拒绝，日志表现为 "Could not find a valid Docker environment"。
            // 1.44 是两边都支持的交集，显式指定即可兼容新旧引擎。
            // 用 setProperty 而非硬编码在配置里：只影响测试进程，不影响被测应用的运行期。
            if (System.getProperty("api.version") == null) {
                System.setProperty("api.version", "1.44");
            }
            return DockerClientFactory.instance().isDockerAvailable();
        } catch (Throwable t) {
            // 探测本身不允许失败：拿不到 Docker 就是不可用，交给上层跳过
            return false;
        }
    }
}
