-- =====================================================================
-- 增量迁移 V1：为 reservation 增加 cancel_time 与配额统计索引
--
-- 背景：取消配额按「取消动作发生的自然月」统计，因此必须单独记录取消时刻。
--       不能复用 update_time —— 签到、超时释放、任何更新都会刷新它，语义不可靠。
--
-- 用法：mysql -uroot -p < sql/migration/V1__add_cancel_time.sql
-- 特性：幂等，重复执行不报错；不重建表、不动已有数据
-- =====================================================================
USE study_room;

DROP PROCEDURE IF EXISTS migrate_v1_cancel_time;

DELIMITER //
CREATE PROCEDURE migrate_v1_cancel_time()
BEGIN
    -- ① 加列：仅当不存在时
    IF NOT EXISTS (SELECT 1
                   FROM information_schema.COLUMNS
                   WHERE TABLE_SCHEMA = DATABASE()
                     AND TABLE_NAME = 'reservation'
                     AND COLUMN_NAME = 'cancel_time') THEN
        ALTER TABLE reservation
            ADD COLUMN cancel_time DATETIME DEFAULT NULL
                COMMENT '取消时间，自然月取消次数统计依据' AFTER active_flag;
    END IF;

    -- ② 加索引：配额查询的固定条件为 (user_id, status, cancel_time 区间)
    --    现有 idx_user_date(user_id, reserve_date) 用不上 cancel_time，会退化为按用户全扫
    IF NOT EXISTS (SELECT 1
                   FROM information_schema.STATISTICS
                   WHERE TABLE_SCHEMA = DATABASE()
                     AND TABLE_NAME = 'reservation'
                     AND INDEX_NAME = 'idx_user_status_cancel') THEN
        ALTER TABLE reservation
            ADD KEY idx_user_status_cancel (user_id, status, cancel_time)
                COMMENT '自然月取消次数统计';
    END IF;
END //
DELIMITER ;

CALL migrate_v1_cancel_time();
DROP PROCEDURE migrate_v1_cancel_time;
