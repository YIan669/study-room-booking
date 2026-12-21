package com.example.studyroom.config;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.studyroom.entity.Seat;
import com.example.studyroom.entity.User;
import com.example.studyroom.mapper.SeatMapper;
import com.example.studyroom.mapper.UserMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Value;   // 读取配置项的注解

/**
 * 开发环境初始化数据
 * 只在表为空时插入，重复启动不会产生脏数据
 */
@Component
public class DataInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DataInitializer.class);

    private final SeatMapper seatMapper;
    private final UserMapper userMapper;
    private final PasswordEncoder passwordEncoder;

    private final String defaultPassword;   // 初始账号密码，从配置文件读取，不在代码里写死
    private final boolean enabled;          // 是否允许初始化演示数据（生产必须关掉）

    public DataInitializer(SeatMapper seatMapper,
                           UserMapper userMapper,
                           PasswordEncoder passwordEncoder,
                           @Value("${app.init.default-password:123456}") String defaultPassword,
                           @Value("${app.init.enabled:true}") boolean enabled) {
        this.seatMapper = seatMapper;
        this.userMapper = userMapper;
        this.passwordEncoder = passwordEncoder;
        this.defaultPassword = defaultPassword;   // 把配置值存进字段，供创建账号时使用
        this.enabled = enabled;
    }

    @Override
    public void run(ApplicationArguments args) {
        // 生产环境把 app.init.enabled 设为 false：
        // 否则每次部署都会自动生成 admin/123456 这类演示账号，等于给系统留一把公共钥匙
        if (!enabled) {
            log.info("演示数据初始化已关闭（app.init.enabled=false）");
            return;
        }
        initSeats();    // 空库才插座位
        initUsers();    // 空库才插账号
    }


    /** 两个自习室各 6 个座位 */
    private void initSeats() {
        Long count = seatMapper.selectCount(null);
        if (count != null && count > 0) {
            return;
        }
        String[] rooms = {"A101", "A102"};
        for (String room : rooms) {
            for (int i = 1; i <= 6; i++) {
                Seat s = new Seat();
                s.setRoomNo(room);
                s.setSeatNo(String.format("%02d", i));       // 座位号补零，便于排序
                s.setHasSocket(i % 2 == 0 ? 1 : 0);          // 双号有电源
                s.setStatus(1);
                seatMapper.insert(s);
            }
        }
        log.info("初始化座位完成：2 个自习室共 12 个座位");
    }

    /**
     * 压测用账号：demo / admin / user1..user5
     * createUser 内部已做 upsert 守卫（存在则跳过），所以每次启动都无脑调用也安全
     */
    private void initUsers() {
        createUser("admin", "管理员", 1);     // 管理员，优先确保存在
        createUser("demo", "演示账号", 0);
        for (int i = 1; i <= 5; i++) {
            createUser("user" + i, "压测账号" + i, 0);
        }
    }

    private void createUser(String username, String nickname, int role) {
        User exist = userMapper.selectOne(
                Wrappers.<User>lambdaQuery().eq(User::getUsername, username));
        if (exist != null) {
            return;
        }
        User u = new User();
        u.setUsername(username);
        u.setPassword(passwordEncoder.encode(defaultPassword));
        u.setNickname(nickname);
        u.setRole(role);
        u.setStatus(1);
        userMapper.insert(u);
    }
}
