-- 仅对使用旧版 uk_user_activity 的库执行一次，新库只需运行 001_init.sql。
-- 取消记录的标志为 NULL，可以保留多条历史记录。有效订单统一占用同一个唯一键。
ALTER TABLE tb_seckill_order
    ADD COLUMN active_flag TINYINT GENERATED ALWAYS AS (CASE WHEN status IN (1, 2) THEN 1 ELSE NULL END) VIRTUAL,
    DROP INDEX uk_user_activity,
    ADD UNIQUE KEY uk_user_activity (user_id, activity_id, active_flag);
