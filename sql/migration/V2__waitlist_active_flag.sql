-- =====================================================================
-- 增量迁移 V2：候补表唯一键修复 + 一人一时段唯一排队约束
--
-- 背景（真实缺陷）：
--   旧唯一键 uk_wait_seat_date_slot_user(seat_id, reserve_date, slot_code, user_id)
--   没有 active_flag。用户排过一次队后，无论最终是「已递补 / 已取消 / 递补失败」，
--   这条历史记录都会永久占住该唯一键 —— 同一座位同一时段再也排不进去，
--   接口还会误报「你已在该座位的候补队列中」。
--
-- 做法（与 reservation 表完全对齐）：
--   active_flag = 1     在队中，参与唯一索引
--   active_flag = NULL  已终结，MySQL 唯一索引允许多个 NULL，历史记录可无限堆积
--
-- 用法：mysql -uroot -p --default-character-set=utf8mb4 < sql/migration/V2__waitlist_active_flag.sql
-- 特性：幂等，可重复执行；不动表结构之外的数据（仅收敛重复排队的历史脏数据）
-- =====================================================================
USE study_room;
-- 显式声明连接字符集：Windows 版 mysql CLI 默认按 GBK 解析脚本文件，
-- 不声明会把中文注释（索引 COMMENT）写成乱码
SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS migrate_v2_waitlist_active_flag;

DELIMITER //
CREATE PROCEDURE migrate_v2_waitlist_active_flag()
BEGIN
    -- ① 加列：仅在不存在时。默认 1，保证老数据回填前语义正确
    IF NOT EXISTS (SELECT 1
                   FROM information_schema.COLUMNS
                   WHERE TABLE_SCHEMA = DATABASE()
                     AND TABLE_NAME = 'waitlist'
                     AND COLUMN_NAME = 'active_flag') THEN
        ALTER TABLE waitlist
            ADD COLUMN active_flag TINYINT DEFAULT 1
                COMMENT '占用标记：1-在队中 NULL-已终结（参与唯一索引）' AFTER status;
    END IF;

    -- ② 回填历史终态记录：status<>0（已递补/已取消/递补失败）一律视为已终结
    --    必须在建新索引之前执行，否则多条历史记录同时带着 1，新索引直接建不起来
    UPDATE waitlist
    SET active_flag = NULL
    WHERE status <> 0
      AND active_flag = 1;

    -- ③ 删掉旧唯一键（4 列），它的语义已经错了
    IF EXISTS (SELECT 1
               FROM information_schema.STATISTICS
               WHERE TABLE_SCHEMA = DATABASE()
                 AND TABLE_NAME = 'waitlist'
                 AND INDEX_NAME = 'uk_wait_seat_date_slot_user') THEN
        ALTER TABLE waitlist DROP INDEX uk_wait_seat_date_slot_user;
    END IF;

    -- ④ 建新唯一键（尾部追加 active_flag）：同一座位同时段同一人，只允许一条「在队中」
    IF NOT EXISTS (SELECT 1
                   FROM information_schema.STATISTICS
                   WHERE TABLE_SCHEMA = DATABASE()
                     AND TABLE_NAME = 'waitlist'
                     AND INDEX_NAME = 'uk_wait_seat_date_slot_user_flag') THEN
        ALTER TABLE waitlist
            ADD UNIQUE KEY uk_wait_seat_date_slot_user_flag
                (seat_id, reserve_date, slot_code, user_id, active_flag)
                COMMENT '同一座位同时段禁止重复排队（仅约束在队中的记录）';
    END IF;

    -- ⑤ 旧数据兼容：新约束「一人一时段只能排一个队」可能和历史数据冲突
    --    收敛规则：同一 (user_id, reserve_date, slot_code) 的多条排队中记录，
    --    只保留 create_time 最早的一条，其余标记为「递补失败(3)」并释放唯一键。
    --    不删除数据，历史仍可查询；重复执行不会重复处理（处理过的 active_flag 已为 NULL）。
    UPDATE waitlist w
        JOIN (SELECT id
              FROM (SELECT id,
                           ROW_NUMBER() OVER (
                               PARTITION BY user_id, reserve_date, slot_code
                               ORDER BY create_time ASC, id ASC
                               ) AS rn
                    FROM waitlist
                    WHERE status = 0
                      AND active_flag = 1) ranked
              WHERE ranked.rn > 1) dup ON dup.id = w.id
    SET w.status      = 3,
        w.fail_reason = '同一时段已在其他座位的候补队列中，由迁移 V2 收敛',
        w.active_flag = NULL;

    -- ⑥ 建新唯一键：一人同一时段只能存在一条「在队中」的候补
    IF NOT EXISTS (SELECT 1
                   FROM information_schema.STATISTICS
                   WHERE TABLE_SCHEMA = DATABASE()
                     AND TABLE_NAME = 'waitlist'
                     AND INDEX_NAME = 'uk_wait_user_date_slot_flag') THEN
        ALTER TABLE waitlist
            ADD UNIQUE KEY uk_wait_user_date_slot_flag
                (user_id, reserve_date, slot_code, active_flag)
                COMMENT '同一用户同一时段只能排一个队（仅约束在队中的记录）';
    END IF;
END //
DELIMITER ;

CALL migrate_v2_waitlist_active_flag();
DROP PROCEDURE migrate_v2_waitlist_active_flag;
