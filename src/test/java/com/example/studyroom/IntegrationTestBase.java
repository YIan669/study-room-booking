package com.example.studyroom;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 集成测试基类
 * 默认用 Testcontainers 启动真实的 MySQL 8 与 Redis；H2 无法复现 MySQL 的唯一索引与锁语义。
 * 若本机 Testcontainers 与 Docker 版本不兼容，可设置 IT_EXTERNAL=true，
 * 直接连接手动启动的 MySQL(13306) 与 Redis(16379)。
 *
 * 没有 Docker 且未设置 IT_EXTERNAL 时，本类整体跳过（构建仍然是成功的），
 * 而不是因为容器起不来把整个 mvn package 判成失败。
 *
 * 注意：JUnit 的条件注解不会从父类继承，子类必须自己再标一次
 * （@EnabledIf("com.example.studyroom.DockerSupport#isTestEnvironmentReady")），
 * 这里的标注只起声明作用，并不生效。
 */
@SpringBootTest
@ActiveProfiles("test")
@EnabledIf("com.example.studyroom.DockerSupport#isTestEnvironmentReady")
public abstract class IntegrationTestBase {

    private static final boolean EXTERNAL = "true".equalsIgnoreCase(System.getenv("IT_EXTERNAL"));
    private static final String DEFAULT_MYSQL_URL = "jdbc:mysql://127.0.0.1:13306/study_room"
            + "?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
            + "&useSSL=false&allowPublicKeyRetrieval=true";

    /** 容器只启动一次，所有测试类共享，避免每个用例都支付启动成本 */
    protected static MySQLContainer<?> MYSQL;
    protected static GenericContainer<?> REDIS;

    static {
        // 再判一次 Docker：@EnabledIf 已挡掉不可用的场景，这里做防御，避免任何路径下裸起容器
        if (!EXTERNAL && DockerSupport.isAvailable()) {
            MYSQL = new MySQLContainer<>(DockerImageName.parse("mysql:8.0"))
                    .withDatabaseName("study_room")
                    .withUsername("study")
                    .withPassword("study")
                    // schema.sql 开头有 CREATE DATABASE / USE，用 root 执行避免库级权限差异
                    .withEnv("MYSQL_ROOT_HOST", "%");
            REDIS = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
                    .withExposedPorts(6379);
            MYSQL.start();
            REDIS.start();
        }
    }

    @DynamicPropertySource
    static void registerContainerProperties(DynamicPropertyRegistry registry) {
        if (EXTERNAL) {
            registry.add("spring.datasource.url", () -> env("IT_MYSQL_URL", DEFAULT_MYSQL_URL));
            registry.add("spring.datasource.username", () -> env("IT_MYSQL_USERNAME", "root"));
            registry.add("spring.datasource.password", () -> env("IT_MYSQL_PASSWORD", "study"));
            registry.add("spring.data.redis.host", () -> env("IT_REDIS_HOST", "127.0.0.1"));
            registry.add("spring.data.redis.port",
                    () -> Integer.parseInt(env("IT_REDIS_PORT", "16379")));
            return;
        }
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", () -> "root");
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    private static String env(String key, String defaultValue) {
        String value = System.getenv(key);
        return value == null || value.isBlank() ? defaultValue : value;
    }

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    @Autowired
    protected StringRedisTemplate stringRedisTemplate;

    /**
     * 每个用例前清空业务数据和 Redis。
     * 只清预约与候补，保留 DataInitializer 初始化的座位和账号；
     * 不能用 @Transactional 回滚：并发用例的线程看不到未提交的数据。
     */
    @BeforeEach
    void cleanState() {
        jdbcTemplate.update("TRUNCATE TABLE reservation");
        jdbcTemplate.update("TRUNCATE TABLE waitlist");
        try (RedisConnection connection = stringRedisTemplate.getConnectionFactory().getConnection()) {
            connection.serverCommands().flushDb();
        }
    }
}
