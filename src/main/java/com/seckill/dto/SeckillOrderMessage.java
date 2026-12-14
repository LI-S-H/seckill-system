package com.seckill.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;

/** 入口生成的订单号、抢购场次编号和已认证用户编号。重试必须复用原订单号。 */
public record SeckillOrderMessage(
        @JsonSerialize(using = ToStringSerializer.class)
        long orderId,
        long activityId,
        long userId) {
    public SeckillOrderMessage {
        if (orderId <= 0 || activityId <= 0 || userId <= 0) {
            throw new IllegalArgumentException("订单、活动和用户编号必须为正数");
        }
    }
}
