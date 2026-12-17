-- 仅供旧版 001（已应用 002 或已含 active_flag）升级一次。新建库直接使用最新版 001。
-- 先执行 SHOW CREATE TABLE tb_seckill_order 核对旧约束 tb_seckill_order_chk_1 是否限制 status IN (1,2,4)。
-- 回退前须确认无 status=5 的记录，切勿将创建失败订单改写为已取消。
ALTER TABLE tb_seckill_order
    DROP CHECK tb_seckill_order_chk_1,
    MODIFY COLUMN status TINYINT NOT NULL DEFAULT 1 COMMENT '1 待支付，2 已支付，4 已取消，5 创建失败',
    ADD CONSTRAINT chk_seckill_order_status CHECK (status IN (1,2,4,5));
