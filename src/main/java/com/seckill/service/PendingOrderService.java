package com.seckill.service;

import com.seckill.config.SeckillProperties;
import com.seckill.dto.SeckillOrderMessage;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class PendingOrderService {
    private final StringRedisTemplate redis;

    /**
     * 仅在 Broker 确认 SEND_OK 后移除原订单的待投递记录。重复确认时成员可以已不存在。
     * @param order 已确认投递的订单消息，订单号用于隔离同一用户的后续购买
     */
    public void remove(SeckillOrderMessage order) {
        String member = order.userId() + ":" + order.orderId();
        redis.opsForZSet().remove(SeckillProperties.pendingKey(order.activityId()), member);
    }
}
