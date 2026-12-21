-- =====================================================================
-- 增量迁移 V3：reservation 增加 cancel_by，区分「用户主动取消」与「管理员强制取消」
--
-- 背景（真实缺陷）：
--   管理员强制取消复用用户取消的那条 UPDATE，同样写入 cancel_time，
--   而月度配额正是按「status = 2 且 cancel_time 落在本月」计数的。
--   结果是管理员介入纠纷取消一次，用户当月 3 次额度就被白扣一次。
--
-- 做法：
--   cancel_by = 0   用户主动取消，计入月度配额（默认值，历史数据自动回填为 0）
--   cancel_by = 1   管理员强制取消，不计入用户配额
--
-- 用法：mysql -uroot -p --default-character-set=utf8mb4 < sql/migration/V3__add_cancel_by.sql
-- 特性：幂等，可重复执行；只加列，不改任何业务数据
-- =====================================================================
USE study_room;
-- 显式声明字符集，避免 Windows 版 mysql CLI 按 GBK 解析把中文注释写成乱码
SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS migrate_v3_add_cancel_by;

DELIMITER //
CREATE PROCEDURE migrate_v3_add_cancel_by()
BEGIN
    IF NOT EXISTS (SELECT 1
                   FROM information_schema.COLUMNS
                   WHERE TABLE_SCHEMA = DATABASE()
                     AND TABLE_NAME = 'reservation'
                     AND COLUMN_NAME = 'cancel_by') THEN
        ALTER TABLE reservation
            ADD COLUMN cancel_by TINYINT NOT NULL DEFAULT 0
                COMMENT '取消主体：0-用户主动 1-管理员强制（仅 status=2 有效，配额只统计 0）'
                AFTER cancel_time;
    END IF;
END //
DELIMITER ;

CALL migrate_v3_add_cancel_by();
DROP PROCEDURE migrate_v3_add_cancel_by;
