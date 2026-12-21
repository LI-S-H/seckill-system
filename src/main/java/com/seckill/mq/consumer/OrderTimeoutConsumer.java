package com.seckill.mq.consumer;

import com.seckill.enums.OrderCancelReason;
import com.seckill.enums.OrderCancelResult;
import com.seckill.mq.message.OrderTimeoutMessage;
import com.seckill.service.SeckillOrderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;


/** 消费超时提醒延迟消息，只负责提醒，最终复用统一 TIMEOUT 取消入口。 */
@Slf4j
@Component
@Profile("cloud")
@ConditionalOnProperty(prefix = "seckill.mq", name = "timeout-consumer-enabled", havingValue = "true")
@RocketMQMessageListener(
        topic = "${seckill.mq.timeout-topic}",
        consumerGroup = "${seckill.mq.timeout-consumer-group}",
        maxReconsumeTimes = 3)
@RequiredArgsConstructor
public class OrderTimeoutConsumer implements RocketMQListener<OrderTimeoutMessage> {
    private final SeckillOrderService orderService;

    /** 逐单检查主库状态。单笔异常留给到期扫描，避免重投整批提醒。 */
    @Override
    public void onMessage(OrderTimeoutMessage message) {
        for (long orderId : message.orderIds()) {
            try {
                OrderCancelResult result = orderService.cancel(orderId, null, OrderCancelReason.TIMEOUT);
                if (result == OrderCancelResult.UNAVAILABLE || result == OrderCancelResult.UNKNOWN) {
                    log.warn("订单 {} 超时取消结果 {}，待支付订单由扫描重查", orderId, result);
                }
            } catch (RuntimeException e) {
                log.error("订单 {} 超时取消异常，待支付订单由扫描重查", orderId, e);
            }
        }
    }
}
