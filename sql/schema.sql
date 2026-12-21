-- =============================================================
-- 自习室座位预约系统 - 建表脚本（MySQL 8.0）
-- 四张核心表：user / seat / reservation / waitlist
-- =============================================================

CREATE DATABASE IF NOT EXISTS `study_room`
    DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;

USE `study_room`;

-- -------------------------------------------------------------
-- 1. 用户表
-- -------------------------------------------------------------
DROP TABLE IF EXISTS `user`;
CREATE TABLE `user`
(
    `id`          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    `username`    VARCHAR(32)     NOT NULL COMMENT '登录名',
    `password`    VARCHAR(100)    NOT NULL COMMENT 'BCrypt 加密后的密码',
    `nickname`    VARCHAR(32)     NOT NULL DEFAULT '' COMMENT '昵称',
    `role`        TINYINT         NOT NULL DEFAULT 0 COMMENT '角色：0-普通用户 1-管理员',
    `status`      TINYINT         NOT NULL DEFAULT 1 COMMENT '状态：1-正常 0-禁用',
    `create_time` DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_username` (`username`) COMMENT '登录名全局唯一'
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT '用户表';

-- -------------------------------------------------------------
-- 2. 座位表
-- -------------------------------------------------------------
DROP TABLE IF EXISTS `seat`;
CREATE TABLE `seat`
(
    `id`          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    `room_no`     VARCHAR(16)     NOT NULL COMMENT '自习室编号',
    `seat_no`     VARCHAR(16)     NOT NULL COMMENT '座位编号',
    `has_socket`  TINYINT         NOT NULL DEFAULT 0 COMMENT '是否有电源：1-有 0-无',
    `status`      TINYINT         NOT NULL DEFAULT 1 COMMENT '状态：1-可用 0-停用',
    `create_time` DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_room_seat` (`room_no`, `seat_no`) COMMENT '同一自习室内座位编号唯一'
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT '座位表';

-- -------------------------------------------------------------
-- 3. 预约表
-- 并发正确性完全依赖 uk_seat_date_slot_flag 这个唯一索引：
--   seat_id + reserve_date + slot_code 相同的“有效”预约只允许存在一条。
-- active_flag 必须参与唯一索引：取值 1 表示占用中，置 NULL 表示已释放（取消/过期）。
-- 若不加 active_flag，一旦用户取消，该座位该时段将永远无法再被预约；
-- 而 MySQL 唯一索引允许多个 NULL，正好用来容纳多条历史终态记录。
-- -------------------------------------------------------------
DROP TABLE IF EXISTS `reservation`;
CREATE TABLE `reservation`
(
    `id`               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    `user_id`          BIGINT UNSIGNED NOT NULL COMMENT '预约人',
    `seat_id`          BIGINT UNSIGNED NOT NULL COMMENT '座位',
    `reserve_date`     DATE            NOT NULL COMMENT '预约日期',
    `slot_code`        VARCHAR(16)     NOT NULL COMMENT '时段编码：MORNING/AFTERNOON/EVENING',
    `slot_start`       DATETIME        NOT NULL COMMENT '时段开始时间',
    `slot_end`         DATETIME        NOT NULL COMMENT '时段结束时间',
    `checkin_deadline` DATETIME        NOT NULL COMMENT '签到截止时间，超时未签到则释放',
    `cancel_time`      DATETIME                 DEFAULT NULL COMMENT '取消时间，自然月取消次数统计依据',
    `cancel_by`        TINYINT         NOT NULL DEFAULT 0 COMMENT '取消主体：0-用户主动 1-管理员强制（仅 status=2 有效，配额只统计 0）',
    `status`           TINYINT         NOT NULL DEFAULT 0 COMMENT '状态：0-待签到 1-已签到 2-已取消 3-已过期释放',
    `source`           TINYINT         NOT NULL DEFAULT 0 COMMENT '来源：0-自主预约 1-候补递补',
    `active_flag`      TINYINT                  DEFAULT 1 COMMENT '占用标记：1-占用中 NULL-已释放（参与唯一索引）',
    `create_time`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_seat_date_slot_flag` (`seat_id`, `reserve_date`, `slot_code`, `active_flag`) COMMENT '并发占座的最终防线',
    UNIQUE KEY `uk_user_date_slot_flag` (`user_id`, `reserve_date`, `slot_code`, `active_flag`) COMMENT '同一用户同一时段只能占一个座位',
    KEY `idx_user_date` (`user_id`, `reserve_date`) COMMENT '我的预约列表查询',
    KEY `idx_user_status_cancel` (`user_id`, `status`, `cancel_time`) COMMENT '自然月取消次数统计',
    KEY `idx_status_deadline` (`status`, `checkin_deadline`) COMMENT '兜底扫描超时未签到'
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT '预约表';

-- -------------------------------------------------------------
-- 4. 候补表
-- 座位被占满时用户排队，座位释放后按 create_time 先来先得递补。
-- active_flag 必须参与唯一索引，理由同 reservation 表：
--   1 表示在队中，NULL 表示已终结（递补成功/取消/递补失败），
--   否则用户排过一次队之后永远无法再排同一座位同一时段。
-- -------------------------------------------------------------
DROP TABLE IF EXISTS `waitlist`;
CREATE TABLE `waitlist`
(
    `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    `user_id`      BIGINT UNSIGNED NOT NULL COMMENT '候补人',
    `seat_id`      BIGINT UNSIGNED NOT NULL COMMENT '座位',
    `reserve_date` DATE            NOT NULL COMMENT '预约日期',
    `slot_code`    VARCHAR(16)     NOT NULL COMMENT '时段编码',
    `status`       TINYINT         NOT NULL DEFAULT 0 COMMENT '状态：0-排队中 1-已递补 2-已取消 3-递补失败 4-超时放弃',
    `active_flag`  TINYINT                  DEFAULT 1 COMMENT '占用标记：1-在队中 NULL-已终结（参与唯一索引）',
    `fail_reason`  VARCHAR(128)             DEFAULT NULL COMMENT '递补失败原因',
    `create_time`  DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '排队时间，递补排序依据',
    `update_time`  DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_wait_seat_date_slot_user_flag` (`seat_id`, `reserve_date`, `slot_code`, `user_id`, `active_flag`) COMMENT '同一座位同时段禁止重复排队（仅约束在队中的记录）',
    UNIQUE KEY `uk_wait_user_date_slot_flag` (`user_id`, `reserve_date`, `slot_code`, `active_flag`) COMMENT '同一用户同一时段只能排一个队（仅约束在队中的记录）',
    KEY `idx_pick` (`seat_id`, `reserve_date`, `slot_code`, `status`, `create_time`) COMMENT '递补取队首的覆盖索引'
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT '候补队列表';
