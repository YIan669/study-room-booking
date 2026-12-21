package com.example.studyroom.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 用户实体，对应 user 表
 */
@Data
@TableName("`user`") // 表名加反引号，避免与 MySQL 关键字冲突
public class User {

    @TableId(type = IdType.AUTO) // 主键由数据库自增
    private Long id;

    private String username;     // 登录名

    /**
     * BCrypt 密文
     * @JsonIgnore 是最后一道防线：管理端 /api/admin/table?name=user 会把实体直接序列化返回，
     * 只在 Service 里 setPassword(null) 挡不住所有出口，字段级屏蔽才能保证任何响应都不带哈希
     */
    @JsonIgnore
    private String password;
    private String nickname;     // 昵称
    private Integer role;        // 0-普通 1-管理员
    private Integer status;      // 1-正常 0-禁用
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
