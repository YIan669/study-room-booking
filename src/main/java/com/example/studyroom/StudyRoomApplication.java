package com.example.studyroom;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 自习室座位预约系统启动类
 */
@SpringBootApplication
@MapperScan("com.example.studyroom.mapper") // 扫描 MyBatis-Plus Mapper 接口
@EnableScheduling                          // 开启定时任务，延迟队列轮询依赖它
public class StudyRoomApplication {

    public static void main(String[] args) {
        SpringApplication.run(StudyRoomApplication.class, args);
    }
}
