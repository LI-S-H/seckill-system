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

    /** 消费超时提醒，按主库状态决定 ACK、交给扫描或调用统一取消入口。 */
    @Override
    public void onMessage(OrderTimeoutMessage message) {
        // 统一入口一次读取状态与数据库到期标志，提前到达的消息由到期扫描兜底。
        long orderId = message.orderId();
        OrderCancelResult result = orderService.cancel(orderId, null, OrderCancelReason.TIMEOUT);
        switch (result) {
            case CANCELLED, ALREADY_CANCELLED, PAID, FAILED, NOT_FOUND, NOT_DUE ->
                    log.info("订单 {} 超时取消结果 {}，确认消息", orderId, result);
            case UNAVAILABLE, UNKNOWN -> {
                // 半消息未发出或结果未知，不能静默确认，抛异常触发有界重试，耗尽进死信。
                log.error("订单 {} 超时取消结果 {}，触发重试", orderId, result);
                throw new IllegalStateException("订单 " + orderId + " 超时取消结果 " + result + "，需要重试");
            }
        }
    }
}
