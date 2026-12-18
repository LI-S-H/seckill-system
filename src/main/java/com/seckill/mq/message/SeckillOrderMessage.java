package com.seckill.mq.message;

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

    /** 待投递和异常集合统一使用的成员格式，避免 Lua 将长订单号转换成浮点数。 */
    public String member() {
        return userId + ":" + orderId;
    }

    /**
     * 将活动编号和原始成员还原为消息。
     * 成员格式必须严格为 userId:orderId，禁止改变格式，否则确认回调无法精确删除。
     * 待投递集合和异常集合共用同一成员格式。
     *
     * @param activityId 活动编号
     * @param member Redis ZSet 中的原始成员
     * @return 还原后的订单消息
     */
    public static SeckillOrderMessage parse(long activityId, String member) {
        int split = member.indexOf(':');
        if (split <= 0) {
            throw new IllegalArgumentException("订单成员缺少用户或分隔符");
        }
        long userId = Long.parseLong(member.substring(0, split));
        long orderId = Long.parseLong(member.substring(split + 1));
        if (!member.equals(userId + ":" + orderId)) {
            throw new IllegalArgumentException("订单成员格式不规范");
        }
        return new SeckillOrderMessage(orderId, activityId, userId);
    }
}
