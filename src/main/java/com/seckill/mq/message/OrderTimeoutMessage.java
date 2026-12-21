package com.seckill.mq.message;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;

import java.util.HashSet;
import java.util.List;

/** 同一活动本次提交成功的订单号。用字符串传输，避免长整数精度丢失。 */
public record OrderTimeoutMessage(
        @JsonSerialize(contentUsing = ToStringSerializer.class)
        List<Long> orderIds) {

    public OrderTimeoutMessage {
        if (orderIds == null || orderIds.isEmpty() || orderIds.stream().anyMatch(id -> id == null || id <= 0)
                || new HashSet<>(orderIds).size() != orderIds.size()) {
            throw new IllegalArgumentException("超时提醒须包含有效且不重复的订单号");
        }
        orderIds = List.copyOf(orderIds);
    }
}
