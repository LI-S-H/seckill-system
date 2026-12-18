package com.seckill.dto.response;

import java.time.LocalDateTime;

/** 本人订单。订单号以字符串传输，amount 为应付金额（分），status 为 1 待支付、2 已支付、4 已取消、5 创建失败。 */
public record OrderDetail(String orderId, long activityId, long productId, int amount, int status,
                          LocalDateTime createTime, LocalDateTime expireTime,
                          LocalDateTime payTime, LocalDateTime cancelTime) {
}
