package com.seckill.mq.message;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;

/** 超时提醒延迟消息，只携带原订单号，消费时从主库查询订单状态。 */
public record OrderTimeoutMessage(
        @JsonSerialize(using = ToStringSerializer.class)
        long orderId) {

    public OrderTimeoutMessage {
        if (orderId <= 0) {
            throw new IllegalArgumentException("超时提醒消息的订单号必须为正数");
        }
    }
}
