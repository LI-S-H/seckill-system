package com.seckill.dto.internal;

import com.seckill.mq.message.OrderCreateMessage;

/** order 保存原消息身份，failedAtMillis 是异常 ZSet 中的领取时间分值，用于核对本次扫描版本。 */
public record FailedOrder(OrderCreateMessage order, long failedAtMillis) {
    public FailedOrder {
        if (order == null || failedAtMillis <= 0) {
            throw new IllegalArgumentException("异常订单身份或时间无效");
        }
    }

    /** 复用投递时的十进制成员格式，避免 Lua 将长订单号转换成浮点数。 */
    public String member() {
        return order.member();
    }
}
